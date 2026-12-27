package dev.teriri.ledger

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.room.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@Entity(tableName="operation_history")
data class Change(val previous: String?, val current: String?, val undone: Boolean = false,
                  @PrimaryKey(autoGenerate=true) val seq: Long = 0)

@Entity(tableName="terminal")
data class TerminalRecord(@PrimaryKey val name:String, val value:String)

val upgrade1To2 = object: androidx.room.migration.Migration(1,2) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS terminal (name TEXT NOT NULL, value TEXT NOT NULL, PRIMARY KEY(name))")
    }
}

val upgrade2To3 = object: androidx.room.migration.Migration(2,3) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE transactions ADD COLUMN refundOf TEXT")
        db.execSQL("ALTER TABLE transactions ADD COLUMN scheduleKey TEXT")
        db.execSQL("ALTER TABLE transactions ADD COLUMN recurring INTEGER NOT NULL DEFAULT 0")
    }
}

@Dao
interface Journal {
    @Query("SELECT value FROM terminal WHERE name=:key") fun read(key:String): String?
    @Query("DELETE FROM terminal WHERE name='vaultPassword'") fun removeVault()
    @Upsert fun write(record:TerminalRecord)
    @Query("DELETE FROM terminal") fun clearTerminal()
    @Query("SELECT * FROM ledger_settings LIMIT 1") fun settings(): Settings?
    @Query("SELECT * FROM transactions ORDER BY time, id") fun rows(): List<Entry>
    @Upsert fun save(settings: Settings)
    @Upsert fun put(row: Entry)
    @Upsert fun putAll(rows:List<Entry>)
    @Query("DELETE FROM transactions WHERE id=:id") fun remove(id: String)
    @Query("DELETE FROM transactions") fun clear()
    @Insert fun record(change: Change)
    @Query("DELETE FROM operation_history") fun resetHistory()
    @Query("DELETE FROM operation_history WHERE undone=1") fun forgetRedo()
    @Query("DELETE FROM operation_history WHERE seq NOT IN (SELECT seq FROM operation_history ORDER BY seq DESC LIMIT 100)") fun trim()
    @Query("SELECT * FROM operation_history WHERE undone=0 ORDER BY seq DESC LIMIT 1") fun undo(): Change?
    @Query("SELECT * FROM operation_history WHERE undone=1 ORDER BY seq LIMIT 1") fun redo(): Change?
    @Query("SELECT * FROM operation_history") fun changes():List<Change>
    @Update fun update(change: Change)
}

@Database(entities=[Settings::class, Entry::class, Change::class, TerminalRecord::class], version=3)
abstract class LedgerDb: RoomDatabase() {
    abstract fun journal(): Journal
    fun load() = journal().run {
        settings()?.let {
            Book(it, rows(),
                finance=read("finance")?.let { json -> Json.decodeFromString<Finance>(json) } ?: Finance(),
                aliases=read("aliases")?.let { json -> Json.decodeFromString<Map<String,String>>(json) }.orEmpty(),
                rules=read("rules")?.let { json -> Json.decodeFromString<Map<String,String>>(json) }.orEmpty(),
                toolbar=read("toolbar")?.let { json -> Json.decodeFromString<List<String>>(json) }.orEmpty())
        }
    }

    fun replace(book: Book) = runInTransaction {
        book.validate()
        with(journal()) {
            clear()
            resetHistory()
            clearTerminal()
            write(TerminalRecord("aliases",Json.encodeToString(book.aliases)))
            write(TerminalRecord("rules",Json.encodeToString(book.rules)))
            if(book.toolbar.isNotEmpty()) write(TerminalRecord("toolbar",Json.encodeToString(book.toolbar)))
            write(TerminalRecord("finance",Json.encodeToString(book.finance)))
            save(book.settings)
            putAll(book.entries)
        }
    }

    fun changeFinance(transform:(Book)->Book) = runInTransaction {
        val current=requireNotNull(load())
        val updated=transform(current)
        if(updated!=current) {
            updated.validate()
            val existing=current.entries.mapTo(hashSetOf()) { it.id }
            updated.entries.filterNot { it.id in existing }.forEach { journal().put(it) }
            journal().write(TerminalRecord("finance",Json.encodeToString(updated.finance)))
        }
    }

    fun modify(old: Entry?, new: Entry?) = batch(listOfNotNull(old), listOfNotNull(new))

    fun batch(before:List<Entry>, after:List<Entry>) = runInTransaction {
        val dao = journal()
        val current=requireNotNull(load())
        val existing = current.entries.associateBy { it.id }
        val replaced=before.mapTo(hashSetOf()) { it.id }
        checkInput(before.all { existing[it.id] == it } &&
            after.all { it.id !in existing || it.id in replaced }, "資料已變更，請重新查詢")
        if(after.isNotEmpty()) {
            val learned = current.rules.toMutableMap()
            after.filter { it.memo.length in 1..64 }.forEach { learned[(if(it.income) "+" else "-")+it.memo]=it.category }
            dao.write(TerminalRecord("rules",Json.encodeToString(learned)))
        }
        dao.forgetRedo()
        applyRows(dao,before,after)
        dao.record(Change(Json.encodeToString(before),Json.encodeToString(after)))
        dao.trim()
    }

    private fun applyRows(dao:Journal, before:List<Entry>, after:List<Entry>) {
        before.forEach { dao.remove(it.id) }
        dao.putAll(after)
        requireNotNull(load()).validate()
    }

    // Version 1 used a single JSON object or null per side.
    private fun decode(raw:String?):List<Entry> = when {
        raw == null -> emptyList()
        raw.startsWith("[") -> Json.decodeFromString(raw)
        else -> listOf(Json.decodeFromString<Entry>(raw))
    }

    fun moveCategory(income:Boolean,from:String,to:String)=runInTransaction {
        val dao=journal()
        val original=requireNotNull(load())
        val next=original.moveCategory(income,from,to)
        dao.putAll(next.entries.filterIndexed { i,e -> e!=original.entries[i] })
        dao.write(TerminalRecord("rules",Json.encodeToString(next.rules)))
        dao.write(TerminalRecord("finance",Json.encodeToString(next.finance)))
        fun remap(raw:String?)=Json.encodeToString(decode(raw).map {
            if(it.income==income && it.category==from) it.copy(category=to) else it
        })
        dao.changes().forEach { dao.update(it.copy(previous=remap(it.previous),current=remap(it.current))) }
    }

    fun travel(redo: Boolean) = runInTransaction {
        val dao = journal()
        val change = requireNotNull(if (redo) dao.redo() else dao.undo()) { "沒有可執行的操作" }
        val before = decode(change.previous)
        val after = decode(change.current)
        if (redo) applyRows(dao, before, after) else applyRows(dao, after, before)
        dao.update(change.copy(undone = !redo))
    }
}

private const val TRANSFORM = "AES/GCM/NoPadding"
private fun random(size: Int) = ByteArray(size).also { SecureRandom().nextBytes(it) }

private fun seal(key: SecretKey, plain: ByteArray): ByteArray = Cipher.getInstance(TRANSFORM).run {
    init(Cipher.ENCRYPT_MODE, key)
    require(iv.size == 12)
    iv + doFinal(plain)
}

private fun open(key: SecretKey, data: ByteArray): ByteArray = Cipher.getInstance(TRANSFORM).run {
    init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
    doFinal(data, 12, data.size - 12)
}

fun openLedger(context: Context): LedgerDb {
    System.loadLibrary("sqlcipher")
    val alias = "cash.database.v1"
    val name = "cash.db"
    val file = android.util.AtomicFile(context.noBackupFilesDir.resolve("wrapped.key"))
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    val pass = if (file.baseFile.exists()) {
        open(store.getKey(alias, null) as SecretKey, file.readFully())
    } else {
        check(!context.getDatabasePath(name).exists())
        val key = KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").setKeySize(256).build())
            generateKey()
        }
        val bytes = random(32)
        val stream = file.startWrite()
        try {
            stream.write(seal(key, bytes))
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
        bytes
    }
    return Room.databaseBuilder(context.applicationContext, LedgerDb::class.java, name)
        .addMigrations(upgrade1To2,upgrade2To3)
        .openHelperFactory(SupportOpenHelperFactory(pass)).build()
}

object Backup {
    private val magic = "CASH01".toByteArray()
    private fun key(password: String, salt: ByteArray): SecretKey {
        val spec = PBEKeySpec(password.toCharArray(), salt, 600000, 256)
        return try {
            SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
        } finally { spec.clearPassword() }
    }
    fun manual(book:Book,password:String?):ByteArray {
        book.validate()
        return if(password==null) Json.encodeToString(book).toByteArray() else export(book,password)
    }
    fun manualRead(bytes:ByteArray,password:String?):Book =
        if(password==null) Json.decodeFromString<Book>(bytes.decodeToString(throwOnInvalidSequence=true)).also { it.validate() }
        else read(bytes,password)

    fun export(book: Book, password: String): ByteArray {
        book.validate()
        val salt = random(16)
        return magic + salt + seal(key(password, salt), Json.encodeToString(book).toByteArray())
    }
    fun read(bytes: ByteArray, password: String): Book {
        require(bytes.size > 50 && bytes.take(6).toByteArray().contentEquals(magic))
        val json = open(key(password, bytes.copyOfRange(6,22)), bytes.copyOfRange(22, bytes.size))
        return Json.decodeFromString<Book>(String(json, Charsets.UTF_8)).also { it.validate() }
    }
}

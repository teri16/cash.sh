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

@Dao
interface Journal {
    @Query("SELECT * FROM ledger_settings LIMIT 1") fun settings(): Settings?
    @Query("SELECT * FROM transactions ORDER BY time, id") fun rows(): List<Entry>
    @Upsert fun save(settings: Settings)
    @Upsert fun put(row: Entry)
    @Query("DELETE FROM transactions WHERE id=:id") fun remove(id: String)
    @Query("DELETE FROM transactions") fun clear()
    @Insert fun record(change: Change)
    @Query("DELETE FROM operation_history") fun resetHistory()
    @Query("DELETE FROM operation_history WHERE undone=1") fun forgetRedo()
    @Query("DELETE FROM operation_history WHERE seq NOT IN (SELECT seq FROM operation_history ORDER BY seq DESC LIMIT 100)") fun trim()
    @Query("SELECT * FROM operation_history WHERE undone=0 ORDER BY seq DESC LIMIT 1") fun undo(): Change?
    @Query("SELECT * FROM operation_history WHERE undone=1 ORDER BY seq LIMIT 1") fun redo(): Change?
    @Update fun update(change: Change)
}

@Database(entities=[Settings::class, Entry::class, Change::class], version=1)
abstract class LedgerDb: RoomDatabase() {
    abstract fun journal(): Journal
    fun load() = journal().run { settings()?.let { Book(it, rows()) } }

    fun replace(book: Book) = runInTransaction {
        book.validate()
        with(journal()) {
            clear()
            resetHistory()
            save(book.settings)
            book.entries.forEach { put(it) }
        }
    }

    fun modify(old: Entry?, new: Entry?) = runInTransaction {
        val dao = journal()
        val book = requireNotNull(load())
        checkInput(book.entries.find { it.id == (old ?: new)?.id } == old, "資料已變更，請重新查詢")
        dao.forgetRedo()
        applyEntry(dao, old, new)
        dao.record(Change(old?.let { Json.encodeToString(it) }, new?.let { Json.encodeToString(it) }))
        dao.trim()
    }

    private fun applyEntry(dao: Journal, from: Entry?, to: Entry?) {
        if (to == null) dao.remove(requireNotNull(from).id) else dao.put(to)
        requireNotNull(load()).validate()
    }

    fun travel(redo: Boolean) = runInTransaction {
        val dao = journal()
        val change = requireNotNull(if (redo) dao.redo() else dao.undo()) { "沒有可執行的操作" }
        val before = change.previous?.let { Json.decodeFromString<Entry>(it) }
        val after = change.current?.let { Json.decodeFromString<Entry>(it) }
        if (redo) applyEntry(dao, before, after) else applyEntry(dao, after, before)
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

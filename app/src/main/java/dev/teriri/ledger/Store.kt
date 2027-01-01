package dev.teriri.ledger

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.room.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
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

data class PagedEntry(val position:Long,@Embedded val entry:Entry)

@Dao
interface Journal {
    @Query("SELECT value FROM terminal WHERE name=:key") fun read(key:String): String?
    @Query("DELETE FROM terminal WHERE name='vaultPassword'") fun removeVault()
    @Upsert fun write(record:TerminalRecord)
    @Query("DELETE FROM terminal") fun clearTerminal()
    @Query("SELECT * FROM ledger_settings LIMIT 1") fun settings(): Settings?
    @Query("SELECT rowid AS position, * FROM transactions WHERE rowid > :after ORDER BY rowid LIMIT 1000")
    fun page(after:Long):List<PagedEntry>
    @Query("SELECT * FROM transactions WHERE id IN (:ids)") fun matching(ids:List<String>): List<Entry>
    @Upsert fun save(settings: Settings)
    @Upsert fun upsertRows(rows:List<Entry>)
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
    // All writers update this marker in the same SQL transaction. On rollback the
    // previous marker is restored, so an uncommitted in-memory list cannot be reused.
    private data class RowSnapshot(val revision:String,val entries:List<Entry>)
    private var cached:RowSnapshot?=null
    private val order=compareBy<Entry> { it.time }.thenBy { it.id }

    private fun orderedRows():List<Entry> {
        check(inTransaction())
        val dao=journal()
        val revision=dao.read("rowsRevision")
        val snapshot=cached
        if(snapshot!=null && snapshot.revision==revision) return snapshot.entries
        val entries=readRows()
        rememberRows(entries,revision ?: newRevision())
        return requireNotNull(cached).entries
    }

    private fun readRows():List<Entry> {
        val dao=journal()
        val entries=ArrayList<Entry>()
        var cursor=Long.MIN_VALUE
        do {
            val page=dao.page(cursor)
            page.mapTo(entries) { it.entry }
            cursor=page.lastOrNull()?.position ?: break
        } while(page.size==1000)
        entries.sortWith(order)
        return entries
    }

    private fun newRevision():String {
        val id=java.util.UUID.randomUUID().toString()
        journal().write(TerminalRecord("rowsRevision",id))
        return id
    }

    private fun rememberRows(entries:List<Entry>,revision:String) {
        cached=RowSnapshot(revision,java.util.Collections.unmodifiableList(entries))
    }

    private fun writeRows(removed:List<Entry>,added:List<Entry>,newOnly:Boolean=false) {
        check(inTransaction())
        if(removed.isEmpty() && added.isEmpty()) return
        val dao=journal()
        val current=orderedRows()

        removed.forEach { dao.remove(it.id) }
        if(added.isNotEmpty()) dao.upsertRows(added)
        // batch() already checked that these IDs are absent in this transaction.
        if(newOnly && removed.isEmpty()) {
            val rows=ArrayList<Entry>(current.size+added.size)
            rows.addAll(current)
            for(entry in added) {
                val index=rows.binarySearch(entry,order)
                check(index<0)
                rows.add(-index-1,entry)
            }
            rememberRows(rows,newRevision())
            return
        }
        val modified=(removed+added).mapTo(hashSetOf()) { it.id }
        val rows=current.filterNotTo(ArrayList(current.size+added.size)) { it.id in modified }
        // 過濾後的清單仍有序；新增的少數幾筆以二分插入取代全表重新排序。
        // order 以 (time,id) 比較且 id 唯一，不存在相等元素，插入點必定 negative。
        for(entry in added) {
            val index=rows.binarySearch(entry,order)
            check(index<0)
            rows.add(-index-1,entry)
        }
        rememberRows(rows,newRevision())
    }

    internal fun audit():String = runInTransaction<String> {
        // Inspect persisted rows without replacing the live snapshot.
        requireNotNull(readBook(readRows())).auditSummary()
    }

    fun load():Book? = if(inTransaction()) readBook() else runInTransaction<Book?> { readBook() }

    private fun readBook(fresh:List<Entry>?=null) = journal().run {
        settings()?.let {
            Book(it, fresh ?: orderedRows(),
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
            upsertRows(book.entries)
            rememberRows(book.entries.sortedWith(order),newRevision())
        }
    }

    fun changeFinance(transform:(Book)->Book):Book = runInTransaction<Book> {
        val current=requireNotNull(load())
        val updated=transform(current)
        if(updated!=current) {
            val fresh=if(updated.entries===current.entries) emptySet()
                else updated.entries.drop(current.entries.size).mapTo(hashSetOf()) { it.id }
            updated.validate(fresh)
            if(updated.entries!==current.entries) {
                check(updated.entries.size>=current.entries.size &&
                    updated.entries.subList(0,current.entries.size)==current.entries)
                writeRows(emptyList(),updated.entries.drop(current.entries.size))
            }
            journal().write(TerminalRecord("finance",Json.encodeToString(updated.finance)))
        }
        if(updated.entries===current.entries) updated else updated.copy(entries=orderedRows())
    }

    fun modify(old: Entry?, new: Entry?) = batch(listOfNotNull(old), listOfNotNull(new))

    fun batch(before:List<Entry>, after:List<Entry>):Book = runInTransaction<Book> {
        val dao = journal()
        val replaced=before.mapTo(hashSetOf()) { it.id }
        val ids=(replaced+after.map { it.id }).toList()
        checkInput(ids.size in 1..200 && replaced.size==before.size && after.distinctBy { it.id }.size==after.size,
            "交易重複或超出單次操作上限")
        val existing=dao.matching(ids).associateBy { it.id }
        checkInput(before.all { existing[it.id] == it } &&
            after.all { it.id !in existing || it.id in replaced }, "資料已變更，請重新查詢")
        if(after.isNotEmpty()) {
            val learned=dao.read("rules")?.let { Json.decodeFromString<Map<String,String>>(it) }.orEmpty().toMutableMap()
            // 單遍：備註學習規則一次寫入，取代 filter＋forEach 兩趟。
            for(e in after) if(e.refundOf==null && e.memo.length in 1..64) learned[(if(e.income) "+" else "-")+e.memo]=e.category
            dao.write(TerminalRecord("rules",Json.encodeToString(learned)))
        }
        dao.forgetRedo()
        val result=applyRows(dao,before,after,newOnly=before.isEmpty() && after.size==1)
        dao.record(Change(Json.encodeToString(before),Json.encodeToString(after)))
        dao.trim()
        result
    }

    private fun applyRows(dao:Journal, before:List<Entry>, after:List<Entry>,newOnly:Boolean=false):Book {
        // Editing an expense also moves its credits, including when undoing the edit.
        // before 只建一次索引；分類變更與退款搬移兩個掃描都是線性成本。
        val beforeById=before.associateBy { it.id }
        val changes=linkedMapOf<String,String>()
        for(row in after) if(!row.income) {
            val old=beforeById[row.id]
            if(old!=null && old.category!=row.category) changes[row.id]=row.category
        }
        val refunds=if(changes.isEmpty()) emptyList() else orderedRows().mapNotNull { row ->
            val category=row.refundOf?.let { changes[it] } ?: return@mapNotNull null
            if(row.id in beforeById) null else row.copy(category=category)
        }
        writeRows(before,after+refunds,newOnly)
        val updated=requireNotNull(load())
        val deleted=(updated.finance.deleted+before.map { it.id })-after.map { it.id }.toSet()
        val result=if(deleted==updated.finance.deleted) updated else {
            val finance=updated.finance.copy(deleted=deleted)
            dao.write(TerminalRecord("finance",Json.encodeToString(finance)))
            updated.copy(finance=finance)
        }
        result.validate((after+refunds).mapTo(hashSetOf()) { it.id })
        return result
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
        writeRows(emptyList(),next.entries.filterIndexed { i,e -> e!=original.entries[i] })
        dao.write(TerminalRecord("rules",Json.encodeToString(next.rules)))
        dao.write(TerminalRecord("finance",Json.encodeToString(next.finance)))
        fun remap(raw:String?)=Json.encodeToString(decode(raw).map {
            it.remapCategory(income,from,to)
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

@Volatile private var sqlcipherLoaded=false

@Synchronized
fun openLedger(context: Context): LedgerDb {
    if(!sqlcipherLoaded) {
        System.loadLibrary("sqlcipher")
        sqlcipherLoaded=true
    }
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

internal const val BACKUP_LIMIT=32*1024*1024
internal class BackupTooLarge:IllegalArgumentException("備份超過容量限制，檔案上限 32 MiB，解壓後上限 64 MiB")

internal class LimitedSink(private val target:java.io.OutputStream,private val limit:Int):java.io.OutputStream() {
    private var remaining=limit
    override fun write(b:Int) {
        if(remaining<=0) throw BackupTooLarge()
        remaining--
        target.write(b)
    }
    override fun write(b:ByteArray,off:Int,len:Int) {
        if(len>remaining) throw BackupTooLarge()
        remaining-=len
        target.write(b,off,len)
    }
    override fun flush()=target.flush()
}

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
object Backup {
    private val packed="CASH02".toByteArray()
    private fun encode(book:Book,compress:Boolean,limit:Int):ByteArray {
        val bytes=java.io.ByteArrayOutputStream()
        val sink=LimitedSink(bytes,limit)
        if(compress) java.util.zip.GZIPOutputStream(sink).use {
            Json.encodeToStream(book,LimitedSink(it,2*BACKUP_LIMIT))
        } else Json.encodeToStream(book,sink)
        return bytes.toByteArray()
    }
    private val magic = "CASH01".toByteArray()
    private fun key(password: String, salt: ByteArray): SecretKey {
        val spec = PBEKeySpec(password.toCharArray(), salt, 600000, 256)
        return try {
            SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
        } finally { spec.clearPassword() }
    }
    fun manual(book:Book,password:String?):ByteArray {
        if(password!=null) return export(book,password)
        book.validate()
        return encode(book,false,BACKUP_LIMIT)
    }
    fun manualRead(bytes:ByteArray,password:String?):Book =
        if(bytes.size>BACKUP_LIMIT) throw BackupTooLarge()
        else if(password==null) Json.decodeFromString<Book>(bytes.decodeToString(throwOnInvalidSequence=true)).also { it.validate() }
        else read(bytes,password)

    fun export(book: Book, password: String): ByteArray = encrypt(book,password).first

    // Returns the sealed bytes together with the derived key so verification reads can reuse it.
    internal fun encrypt(book: Book, password: String): Pair<ByteArray, SecretKey> {
        book.validate()
        val salt = random(16)
        val k = key(password, salt)
        // Keep CASH01 whenever it fits. Only oversized ledgers need the compressed format.
        val limit=BACKUP_LIMIT-50
        val plain=try { encode(book,false,limit) } catch(_:BackupTooLarge) { null }
        val payload=plain ?: encode(book,true,limit)
        return ((if(plain==null) packed else magic) + salt + seal(k,payload)) to k
    }

    fun read(bytes: ByteArray, password: String, validate: Boolean = true): Book {
        if(bytes.size>BACKUP_LIMIT) throw BackupTooLarge()
        require(bytes.size>50)
        val header=bytes.copyOfRange(0,6)
        val compressed=header.contentEquals(packed)
        require(compressed || header.contentEquals(magic))
        return decode(open(key(password, bytes.copyOfRange(6,22)), bytes.copyOfRange(22, bytes.size)), compressed, validate)
    }

    internal fun read(bytes: ByteArray, k: SecretKey, validate: Boolean): Book {
        if(bytes.size>BACKUP_LIMIT) throw BackupTooLarge()
        require(bytes.size>50)
        val header=bytes.copyOfRange(0,6)
        val compressed=header.contentEquals(packed)
        require(compressed || header.contentEquals(magic))
        return decode(open(k, bytes.copyOfRange(22, bytes.size)), compressed, validate)
    }

    private fun decode(plain: ByteArray, compressed: Boolean, validate: Boolean): Book {
        val input=plain.inputStream()
        if(!compressed) return Json.decodeFromStream<Book>(input).also { if(validate) it.validate() }
        return java.util.zip.GZIPInputStream(input).use { gzip ->
            val limited=object:java.io.FilterInputStream(gzip) {
                var left=2*BACKUP_LIMIT
                override fun read():Int=super.read().also { if(it>=0 && --left<0) throw BackupTooLarge() }
                override fun read(b:ByteArray,off:Int,len:Int):Int {
                    val n=super.read(b,off,len)
                    if(n>0) { left-=n; if(left<0) throw BackupTooLarge() }
                    return n
                }
            }
            Json.decodeFromStream<Book>(limited).also { if(validate) it.validate() }
        }
    }
}

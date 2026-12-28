package dev.teriri.ledger

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import java.time.LocalDate
import kotlin.system.measureTimeMillis

class StorageTest {
    private fun scratch(test:(LedgerDb,()->LedgerDb)->Unit) {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".debug"))
        System.loadLibrary("sqlcipher")
        val name="fixture-"+UUID.randomUUID()+".db"
        val key=ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        fun connect()=Room.databaseBuilder(context,LedgerDb::class.java,name)
            .openHelperFactory(SupportOpenHelperFactory(key.copyOf())).build()
        val db=connect()
        try { test(db,::connect) } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun encryptedLedgerScale()=scratch { db,_ ->
        val settings=Settings(2000000,500000,1000)
        db.replace(Book(settings))
        val day=LocalDate.of(2027,1,1)
        val dates=List(365) { day.minusDays(it.toLong()).toString() }
        var count=0
        for(size in listOf(1000,10000,100000)) {
            val write=measureTimeMillis {
                while(count<size) {
                    val rows=List(1000) {
                        val index=count++
                        val date=dates[index%365]
                        Entry("",10,index%5==0,"分類"+index%20,"10","測試備註".repeat(14)+index,date+"T12:00",
                            settings.ledgerId,id=UUID(0L,index.toLong()).toString())
                    }
                    db.runInTransaction {
                        db.journal().upsertRows(rows)
                        db.journal().write(TerminalRecord("rowsRevision",UUID.randomUUID().toString()))
                    }
                }
            }
            val read=measureTimeMillis {
                val loaded=requireNotNull(db.load())
                assertEquals(size,loaded.entries.size)
                loaded.validate()
                assertEquals(2000000L-size*6,loaded.assets)
                assertEquals((size+364)/365,query(loaded.entries,"ls",day).size)
                assertEquals(size,loaded.report("stat trend 365d",day).rows.size)
            }
            android.util.Log.i("CashFixture","size=$size insertMs=$write loadValidateReportMs=$read")
        }
        val book=requireNotNull(db.load())
        val elapsed=measureTimeMillis {
            val bytes=Backup.export(book,"fixture-only")
            assertEquals("CASH02",String(bytes,0,6,Charsets.US_ASCII))
            val restored=Backup.read(bytes,"fixture-only")
            assertEquals(book,restored)
            android.util.Log.i("CashFixture","verifiedRows="+restored.entries.size+" backupBytes="+bytes.size)
        }
        android.util.Log.i("CashFixture","roundTripMs="+elapsed)
        val extra=Entry("",1,false,"交通","1","實測",day.atTime(14,0).toString(),settings.ledgerId)
        val edit=measureTimeMillis { db.modify(null,extra) }
        assertEquals(1399999L,db.load()!!.assets)
        db.travel(false)
        assertEquals(1400000L,db.load()!!.assets)
        android.util.Log.i("CashFixture","size=100000 modifyMs=$edit")
    }

    @Test fun separateConnectionsAndRollback()=scratch { db,connect ->
        val original=Book(Settings(500,null,1000))
        db.replace(original)
        val other=connect()
        try {
            assertEquals(original,other.load())
            val expense=Entry("",200,false,"餐飲","200","晚餐","2027-01-01T19:00",original.settings.ledgerId)
            db.modify(null,expense)
            assertEquals(300L,other.load()!!.assets)
            val tooMuch=expense.copy(amount=600)
            assertTrue(runCatching { other.modify(expense,tooMuch) }.isFailure)
            assertEquals(expense,other.load()!!.entries.single())
            assertEquals(300L,db.load()!!.assets)
            other.modify(expense,expense.copy(amount=250))
            assertEquals(250L,db.load()!!.assets)
            assertTrue(runCatching { db.modify(expense,null) }.isFailure)
            db.travel(false)
            assertEquals(expense,other.load()!!.entries.single())
            other.replace(original)
            assertEquals(original,db.load())
        } finally { other.close() }
    }

    @Test fun refundTracksExpenseCategory()=scratch { db,connect ->
        val b=Book(Settings(500,null,1000))
        val e=Entry("",300,false,"餐飲","300","午餐","2027-01-01T12:00",b.settings.ledgerId)
        db.replace(b)
        db.modify(null,e)
        db.modify(null,b.refund(e,100,LocalDate.of(2027,1,1)))
        db.modify(e,e.copy(category="生活"))
        assertEquals(listOf("生活","生活"),db.load()!!.entries.map { it.category })
        db.travel(false)
        assertEquals(listOf("餐飲","餐飲"),db.load()!!.entries.map { it.category })
        db.moveCategory(false,"餐飲","飲食")
        val reopened=connect()
        try {
            val book=requireNotNull(reopened.load())
            book.validate()
            assertEquals(listOf("飲食","飲食"),book.entries.map { it.category })
            assertFalse("飲食" in book.categories(true))
            assertEquals(300L,book.assets)
        } finally { reopened.close() }
    }

    @Test fun verifiedSnapshotSchedule()=scratch { db,_ ->
        val base=InstrumentationRegistry.getInstrumentation().targetContext
        val root=base.cacheDir.resolve("snapshot-"+UUID.randomUUID())
        val ctx=object:android.content.ContextWrapper(base) {
            override fun getNoBackupFilesDir()=root
            override fun getSharedPreferences(name:String,mode:Int)=base.getSharedPreferences(root.name,mode)
        }
        val book=Book(Settings(500,null,1000))
        db.replace(book)
        val dao=db.journal()
        dao.write(TerminalRecord("vaultPassword","test-only"))
        dao.write(TerminalRecord("vaultKeep","1"))
        try {
            check(root.createNewFile())
            assertTrue(runCatching { db.snapshot(ctx) }.isFailure)
            assertFalse(dao.read("vaultFailure").isNullOrBlank())
            check(root.delete())
            db.snapshot(ctx)
            val first=ctx.versions().single()
            assertEquals("",dao.read("vaultFailure"))
            assertEquals(book,Backup.read(first.readBytes(),"test-only"))
            db.snapshot(ctx)
            assertEquals(first,ctx.versions().single())
            check(first.delete())
            db.snapshot(ctx)
            val replaced=ctx.versions().single()
            assertNotEquals(first,replaced)
            assertEquals(replaced.nameWithoutExtension,dao.read("vaultVerified"))
            db.snapshot(ctx,true)
            assertNotEquals(replaced,ctx.versions().single())
        } finally {
            ctx.versions().forEach { it.delete() }
            root.resolve("versions").delete()
            root.delete()
            base.deleteSharedPreferences(root.name)
        }
    }

    @Test fun largeDeletionHistory()=scratch { db,_ ->
        val ids=(0L until 60000L).mapTo(hashSetOf()) { UUID(0L,it).toString() }
        val book=Book(Settings(1000,null,100),finance=Finance(deleted=ids))
        db.replace(book)
        assertEquals(book,db.load())
    }
}

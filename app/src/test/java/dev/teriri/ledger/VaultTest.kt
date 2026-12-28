package dev.teriri.ledger
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class VaultTest {
    val book=Book(Settings(2000,1000,500))
    val tea=Entry("茶",50,false,"飲食","50","","2026-12-27T12:00",book.settings.ledgerId)
    @Test fun conflicts() {
        val a=book.copy(entries=listOf(tea))
        val b=a.copy(entries=listOf(tea.copy(amount=80)))
        assertEquals(a,a.merge(b,false))
        assertEquals(b,a.merge(b,true))
        assertEquals(a,book.merge(a,true).merge(a,true))
        assertTrue(runCatching { book.merge(Book(Settings(0,null,100)),true) }.isFailure)
    }
    @Test fun preferencesAndWeeks() {
        val p=Prefs().config("theme","amoled").config("week","1")
        assertTrue(runCatching { p.config("font","50") }.isFailure)
        val day=LocalDate.parse("2026-12-28")
        assertEquals(0,query(listOf(tea),"ls w",day,p.week).size)
        assertEquals(1,query(listOf(tea),"ls w",day,7).size)
    }
    @Test fun plainOnlyWhenRequested() {
        val data=Backup.manual(book,null)
        assertEquals(book,Backup.manualRead(data,null))
        assertTrue(runCatching { Backup.manualRead(data,"password") }.isFailure)
        assertTrue(runCatching { Backup.manualRead("{}".toByteArray(),null) }.isFailure)
    }
    @Test fun limitsAreInclusiveAndRejectStalledStreams() {
        val bytes=byteArrayOf(1,2,3)
        assertArrayEquals(bytes,bytes.inputStream().bounded(3))
        assertThrows(BackupTooLarge::class.java) { bytes.inputStream().bounded(2) }
        val sink=LimitedSink(java.io.ByteArrayOutputStream(),3)
        sink.write(bytes)
        assertThrows(BackupTooLarge::class.java) { sink.write(4) }
        val stalled=object:java.io.InputStream() {
            override fun read()=-1
            override fun read(b:ByteArray,off:Int,len:Int)=0
        }
        assertThrows(IllegalArgumentException::class.java) { stalled.bounded(3) }
    }

    @Test fun invalidLedgerCannotBeRestored() {
        val data=Backup.manual(book.copy(entries=listOf(tea)),null)
        val bad=data.decodeToString().replace("\"amount\":50","\"amount\":0")
        assertThrows(IllegalArgumentException::class.java) { Backup.manualRead(bad.toByteArray(),null) }
    }

    @Test fun encryptedRoundTrip() {
        val bytes=Backup.export(book,"eight123")
        assertEquals("CASH01",String(bytes,0,6,Charsets.US_ASCII))
        assertEquals(book,Backup.read(bytes,"eight123"))
        bytes[bytes.lastIndex]=(bytes.last()+1).toByte()
        assertTrue(runCatching { Backup.read(bytes,"eight123") }.isFailure)
    }
}

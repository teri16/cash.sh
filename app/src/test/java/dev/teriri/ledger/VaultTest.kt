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
    @Test fun encryptedRoundTrip() {
        val bytes=Backup.export(book,"eight123")
        assertEquals(book,Backup.read(bytes,"eight123"))
        bytes[bytes.lastIndex]=(bytes.last()+1).toByte()
        assertTrue(runCatching { Backup.read(bytes,"eight123") }.isFailure)
    }
}

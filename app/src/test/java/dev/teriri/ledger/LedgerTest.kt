package dev.teriri.ledger

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class LedgerTest {
    private val book = Book(Settings(1000,500,300))

    @Test fun exactRounding() {
        assertEquals(334L,Calculator("1000/3").amount())
        assertEquals(1000L,Calculator("1000/3*3").amount())
        assertEquals(350L,Calculator("(1200 + 200) ÷ 4").amount())
        assertEquals(1200L,Calculator("1500*0.8").amount())
        for(bad in listOf("0","2-3","1/0","(2","2+","3#","4*foo")) {
            assertTrue(runCatching { Calculator(bad).amount() }.isFailure)
        }
    }

    @Test fun signsAndFormats() {
        for (s in listOf("早餐50","50 早餐","早餐 50","早餐 -50","-50 早餐","早餐 25+25")) {
            val row = parseEntry(s,book)
            assertEquals("早餐",row.item)
            assertEquals(-50L,row.delta)
        }
        assertFalse(parseEntry("薪水 45000",book).income)
        assertTrue(parseEntry("+45000 薪水",book).income)
        assertTrue(parseEntry("薪水 +45000",book).income)
        assertEquals("聚餐",parseEntry("晚餐 300 @餐飲 //聚餐",book).note)
    }

    @Test fun balancesAndLimits() {
        val rows = listOf("早餐 500","早餐 500","薪水 +80").map { parseEntry(it,book) }
        val updated = book.copy(entries=rows)
        updated.validate()
        assertEquals(Summary(80,80,1000,1000),updated.summary(LocalDate.now()))
        assertTrue(runCatching { updated.copy(entries=rows+parseEntry("早餐 81",book)).validate() }.isFailure)
    }

    @Test fun encryptedBackup() {
        val source = book.copy(entries=listOf(parseEntry("午餐 30+20",book)))
        val bytes = Backup.export(source,"test-only")
        assertEquals(source,Backup.read(bytes,"test-only"))
        assertTrue(runCatching { Backup.read(bytes,"incorrect") }.isFailure)
        bytes[bytes.lastIndex] = (bytes.last()+1).toByte()
        assertTrue(runCatching { Backup.read(bytes,"test-only") }.isFailure)
    }
}

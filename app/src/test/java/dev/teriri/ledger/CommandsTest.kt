package dev.teriri.ledger

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class CommandsTest {
    private val today=LocalDate.of(2026,1,1)
    private val book=Book(Settings(5000,3000,800))
    private fun entry(raw:String)=datedEntry(raw,book,today)

    @Test fun datesAndTimes() {
        val row=entry("昨天 18:30 晚餐 120 //聚餐")
        assertEquals("2025-12-31T18:30",row.time)
        assertEquals("2025-12-26",entry("上週五 早餐 50").date)
        assertEquals("2025-12-15",entry("上個月15號 咖啡 65").date)
        assertEquals("2025-12-29",entry("3天前 飲料 65").date)
        assertEquals("2025-12-25",entry("add -120 午餐 -c 餐飲 -d 2025-12-25").date)
        assertEquals(5L,entry("10/2 午餐").amount)
        assertTrue(runCatching { entry("2025/02/30 午餐 50") }.isFailure)
    }
    @Test fun ranges() {
        val rows=listOf(entry("昨天 早餐 40"),entry("咖啡 50"),entry("+100 薪水"))
        assertEquals(3,query(rows,"ls w",today).size)
        assertEquals(1,query(rows,"ls m @餐飲",today).size)
        assertEquals(1,query(rows,"find 咖啡 -m",today).size)
        assertEquals(1,query(rows,"ls +",today).size)
        assertEquals(2,selectedRows("1~2 2",rows).size)
        assertTrue(runCatching { selectedRows("1~4",rows) }.isFailure)
    }
    @Test fun replayOnlyReads() {
        assertFalse(eligibleReplay("cat add - 娛樂"))
        assertFalse(eligibleReplay("asset set 10"))
        assertTrue(eligibleReplay("asset history"))
    }
    @Test fun aliasesAndSafeReplay() {
        val map=mapOf("餐" to "早餐 50","list" to "ls")
        assertEquals("ls m",expand("list m",map))
        assertFalse(eligibleReplay(expand("餐",map)))
        assertTrue(runCatching { expand("x",mapOf("x" to "y","y" to "x")) }.isFailure)
        assertEquals(map,Backup.read(Backup.export(book.copy(aliases=map),"example!"),"example!").aliases)
    }
    @Test fun independentCalculator() {
        assertEquals("342.5",Calculator("1250/4+30").display())
        assertEquals("-2",Calculator("2-4").display())
    }
}

package dev.teriri.ledger

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class DuplicateTest {
    private val settings=Settings(3000,null,500)
    private val row=Entry("",100,false,"餐飲","100","午餐","2027-01-01T12:00",settings.ledgerId)
    private fun other(time:String)=row.copy(id=java.util.UUID.randomUUID().toString(),time="2027-01-01T"+time)

    @Test fun exactWindowAndDifferentTransactions() {
        assertTrue(row.resembles(other("12:02")))
        assertTrue(row.resembles(other("11:58")))
        assertFalse(row.resembles(other("12:02:00.001")))
        assertFalse(row.resembles(other("12:00").copy(category="交通")))
        assertFalse(row.resembles(other("12:00").copy(refundOf=row.id)))
    }

    @Test fun identifiesBothSourcesAndKeepsLineNumbers() {
        val rows=listOf(null,other("12:01"),other("13:00"),other("13:01"),other("13:05"))
        val flags=duplicateSources(listOf(row),rows)
        assertEquals(setOf(1,3),flags.keys)
        assertTrue(flags.getValue(1).contains("12:00"))
        assertTrue(flags.getValue(3).contains("第 3 筆"))
    }

    @Test fun summaryIncludesRefundsRecurringAndOtherMonths() {
        val day=LocalDate.parse(row.date)
        val entries=listOf(row,other("10:00").copy(recurring=true),
            other("11:00").copy(income=true,amount=25,refundOf=row.id),
            other("09:00").copy(income=true,amount=200),
            other("09:00").copy(date="2026-12-31",time="2026-12-31T09:00"))
        val book=Book(settings,entries)
        assertEquals(Summary(2925,200,175,75,100),book.summary(day))
        assertEquals(book.assets,book.summary(day).assets)
    }
}

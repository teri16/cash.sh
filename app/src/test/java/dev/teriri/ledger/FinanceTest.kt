package dev.teriri.ledger

import org.junit.Assert.*
import org.junit.Test
import java.time.*

class FinanceTest {
    val day=LocalDate.of(2026,1,1)
    private val b=Book(Settings(10000,20000,5000))
    private fun plans(vararg rules:String)=b.copy(finance=Finance(plans=rules.map { schedule(it,b,day) }))

    @Test fun clampAndRecover() {
        val p=plans("每月31日 房租 8000").finance.plans.single()
        assertEquals(listOf(31,28,31,30),p.dates(day,day.plusMonths(4)).map { it.dayOfMonth }.toList())
    }
    @Test fun reserveAndPostOnlyOnce() {
        val book=plans("每月5日 房租 8000","每2個月 電費 ?")
        assertEquals(8000L,book.reserved(day))
        val posted=book.settle(day.plusDays(5))
        assertEquals(1,posted.pending.size)
        assertEquals(0L,posted.book.reserved(day))
        assertEquals(2000L,posted.book.assets)
        assertEquals(0,posted.book.settle(day.plusDays(6)).added.size)
        assertEquals(1000L,posted.book.pay(posted.pending.single(),1000).assets)
    }
    @Test fun insufficientWaitsForManualDecision() {
        val result=plans("每月1日 房租 11000","每月2日 薪水 +5000").settle(day.plusDays(1))
        assertEquals(15000L,result.book.assets)
        assertEquals(0,result.book.settle(day.plusDays(1)).added.size)
        assertEquals(4000L,result.book.pay(result.pending.single(),null).assets)
    }
    @Test fun refundsAndAdjustments() {
        val expense=parseEntry("購物 3000 @購物",b).copy(date=day.toString())
        val next=day.plusMonths(1)
        val refund=b.refund(expense,1000,next)
        val book=b.copy(entries=listOf(expense,refund)).adjust(9000,next,"校正")
        book.validate()
        assertEquals(9000L,book.assets)
        assertEquals(-1000L,book.summary(next).expense)
        assertEquals(0L,book.summary(next).income)
        assertEquals(3000L,book.summary(day).expense)
        assertTrue(runCatching { book.refund(expense,2001,next) }.isFailure)
    }
    @Test fun cutoffAndBudgets() {
        val book=b.copy(finance=Finance(cutoff="04:00",budgets=mapOf("2026-02" to 4000L)))
        assertEquals(day.minusDays(1),book.finance.today(day.atTime(3,59)))
        assertEquals(20000L,book.budget(day))
        assertEquals(4000L,book.budget(day.plusMonths(2)))
        val reserved=plans("每月28日 房租 18000")
        val alerts=reserved.alerts(day)
        assertEquals(2,alerts.second.size)
        assertTrue(alerts.first.alerts(day).second.isEmpty())
    }
}

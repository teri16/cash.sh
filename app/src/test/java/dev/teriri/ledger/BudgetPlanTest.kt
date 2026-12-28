package dev.teriri.ledger

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class BudgetPlanTest {
    val day=LocalDate.parse("2028-02-10")
    val base=Book(Settings(5000,3000,500))
    val rows=listOf("+2000 @薪資","500 @餐飲").map { datedEntry(it,base,day) }
    val book=base.copy(entries=rows,finance=base.finance.withCap("餐飲",500).copy(savingGoal=1200))
    @Test fun leapMonthAndReserve() {
        val plan=schedule("每月25日 房租 500 @生活",book,day)
        val next=book.replacePlan(null,plan,day)
        val state=next.budgetView(day)
        assertEquals(100L,state.daily)
        assertEquals(1950L,state.forecast)
        assertEquals(500L,state.used["生活"])
        assertEquals(1500L,state.saved)
        assertEquals("75.0%",state.rate)
        assertEquals(2000L,next.budgetView(day.withDayOfMonth(29)).daily)
    }
    @Test fun alertsAndRefunds() {
        val independent=book.copy(settings=book.settings.copy(budget=null))
        val (updated,alerts)=independent.alerts(day)
        assertTrue(alerts.any { "餐飲預算已達 100%" in it })
        assertTrue(updated.alerts(day).second.isEmpty())
        val refunded=book.copy(entries=rows+book.refund(rows.last(),200,day))
        assertEquals(300L,refunded.budgetView(day).used["餐飲"])
        assertEquals("85.0%",refunded.budgetView(day).rate)
        assertEquals("無收入",base.budgetView(day).rate)
        assertEquals(0L,book.copy(settings=book.settings.copy(budget=300)).budgetView(day).daily)
    }
    @Test fun settingsRoundTripAndRename() {
        assertEquals(book,Backup.manualRead(Backup.manual(book,null),null))
        assertEquals(500L,book.moveCategory(false,"餐飲","美食").finance.categoryCaps["美食"])
        assertTrue(book.finance.withCap("餐飲",0).categoryCaps.isEmpty())
        assertEquals(1200L,book.merge(base,true).finance.savingGoal)
        assertTrue(runCatching { book.finance.withCap("餐飲",-1) }.isFailure)
    }
}

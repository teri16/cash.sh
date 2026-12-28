package dev.teriri.ledger

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class PortfolioTest {
    private val book=Book(Settings(3000,2000,500))
    private val day=LocalDate.parse("2027-01-15")
    private val fund=Valuation(false,"基金","2026-12-30",500)
    private val loan=Valuation(true,"車貸","2027-01-02",4000)
    private val opening=book.finance.revalue(fund,null).revalue(loan,null)

    @Test fun separateFromSpending() {
        val changed=book.copy(finance=opening)
        changed.validate()
        assertEquals(-500L,opening.portfolio().net(changed.assets))
        assertEquals(book.summary(day),changed.summary(day))
        assertEquals(book.budget(day),changed.budget(day))
        assertEquals(3500L,opening.portfolio("2026-12-31").net(book.assets))
    }
    @Test fun datedReportsAndSettlement() {
        val next=opening.revalue(fund.copy(amount=600,date="2027-01-05"),fund)
        val changed=book.copy(finance=next.revalue(loan.copy(amount=0,date=day.toString()),loan))
        assertTrue("期末淨資產  3,500" in changed.report("stat asset 2026/12",day).lines)
        assertTrue("期末淨資產  3,600" in changed.report("stat asset",day).lines)
        assertEquals(4000L,changed.finance.portfolio("2027-01-14").debts)
    }
    @Test fun sameDayReplacementAndMerge() {
        val a=book.copy(finance=opening)
        val b=a.copy(finance=opening.revalue(fund.copy(amount=700),fund))
        assertEquals(2,b.finance.valuations.size)
        assertEquals(500L,a.merge(b,false).finance.portfolio().investments)
        assertEquals(700L,a.merge(b,true).finance.portfolio().investments)
        assertEquals(a,a.merge(a,false))
        assertEquals(a,Backup.read(Backup.export(a,"test-only"),"test-only"))
        assertEquals(book,Backup.manualRead(Backup.manual(book,null),null))
    }
    @Test fun invalidValuesAndStaleUpdatesRejected() {
        for(v in listOf(fund.copy(name=" "),fund.copy(amount=-1),fund.copy(amount=MAX_AMOUNT+1),fund.copy(date="2026-12-29")))
            assertTrue(runCatching { opening.revalue(v,fund) }.isFailure)
        assertTrue(runCatching { opening.revalue(fund,null) }.isFailure)
        assertTrue(runCatching { opening.copy(valuations=listOf(fund,fund)).validate() }.isFailure)
    }
}

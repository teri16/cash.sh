package dev.teriri.ledger

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class ReliabilityTest {
    private val day=LocalDate.of(2027,1,10)
    private val b=Book(Settings(2000000,50000,1000))
    private val row=Entry("",100,false,"餐飲","100","午餐","2027-01-10T12:00",b.settings.ledgerId)

    @Test fun advanceSkipsSurviveRepeatedEditsAndYearBoundary() {
        val d=LocalDate.of(2026,12,1)
        val p=Schedule("生活",200,false,"生活",d.toString(),"month")
        val paid=b.replacePlan(null,p,d).settle(d).book
        val skipped=paid.pay(paid.outstanding(d).first(),null,true)
        val moved=skipped.replacePlan(p,p.copy(start="2026-12-25"),d)
        val edited=moved.replacePlan(moved.finance.plans.single(),p.copy(start="2026-12-30"),d)
        assertEquals(LocalDate.of(2027,2,28),edited.outstanding(d).first().date)
        assertEquals(0L,edited.reserved(day))
        assertEquals(1,edited.settle(day.plusMonths(1).withDayOfMonth(28)).added.size)
    }

    @Test fun deletedIdsAreExcludedUnlessExplicitlyRestored() {
        val backup=b.copy(entries=listOf(row))
        val deleted=b.copy(finance=Finance(deleted=setOf(row.id)))
        for(prefer in listOf(false,true)) {
            assertEquals(deleted,deleted.merge(backup,prefer))
            assertEquals(backup,deleted.merge(backup,prefer,true))
        }
        assertEquals(deleted,Backup.manualRead(Backup.manual(deleted,null),null))
    }

    @Test fun duplicateUsesAmountMemoDirectionDateAndWindow() {
        val other=row.copy(id=java.util.UUID.randomUUID().toString(),time="2027-01-10T12:02")
        assertTrue(row.resembles(other))
        assertFalse(row.resembles(other.copy(time="2027-01-10T12:02:01")))
        assertFalse(row.resembles(other.copy(note="早餐")))
        assertFalse(row.resembles(other.copy(income=true)))
        assertFalse(row.resembles(row))
    }

    @Test fun compareAcrossNewYearUsesPreviousEqualLengthPeriod() {
        val report=b.report("stat compare 2026-12-30~2027-01-02",day)
        assertTrue("比較基準  2026-12-26 ~ 2026-12-29" in report.lines)
    }

    @Test fun customIntervalStopsAtInclusiveEnd() {
        val p=Schedule("網路費",200,false,"生活","2026-12-31","month",step=2,end="2027-04-30",lead=5)
        assertEquals(listOf("2026-12-31","2027-02-28","2027-04-30"),
            p.dates(day.minusMonths(1),day.plusYears(1)).map { it.toString() }.toList())
    }

    @Test fun pinsAndHiddenSuggestionsDoNotModifyTransactions() {
        val prefs=Prefs(categoryOrder=listOf("-生活"),categoryTint=mapOf("-生活" to "綠"),
            pinnedNotes=listOf("-宵夜"),hiddenNotes=setOf("-午餐"))
        val book=b.copy(entries=listOf(row,row.copy(id=java.util.UUID.randomUUID().toString(),note="宵夜")),
            finance=Finance(prefs=prefs))
        assertEquals("生活",book.frequentCategories(false).first())
        assertEquals(listOf("宵夜"),book.frequentNotes(false,"餐飲"))
        assertEquals(2,book.entries.size)
        val moved=book.moveCategory(false,"生活","住宅")
        assertEquals("住宅",moved.frequentCategories(false).first())
        assertEquals("綠",moved.finance.prefs.categoryTint["-住宅"])
    }

    @Test fun largeBooksBalanceAndReport() {
        val days=List(365) { day.minusDays(it.toLong()).toString() }
        for(size in listOf(1000,10000,100000)) {
            val entries=List(size) { i ->
                val date=days[i%365]
                row.copy(id=java.util.UUID(0L,i.toLong()).toString(),amount=10,expression="10",
                    date=date,time=date+"T08:00",income=i%5==0,category="類別"+(i%80))
            }
            val book=b.copy(entries=entries)
            book.validate()
            assertEquals(2000000L-size*6,book.assets)
            val month=query(entries,"ls m",day)
            assertEquals(month.sumOf(Entry::netExpense),book.summary(day).expense)
            assertEquals(month,book.report("stat compare",day).rows)
            assertEquals(size,book.report("stat trend 365d",day).rows.size)
        }
    }
}

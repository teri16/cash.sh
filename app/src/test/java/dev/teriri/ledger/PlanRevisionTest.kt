package dev.teriri.ledger

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class PlanRevisionTest {
    private val day=LocalDate.of(2026,2,1)
    private val rule=Schedule("住宅",500,false,"住宅",day.toString(),"month",note="管理費")
    private val base=Book(Settings(10000,20000,5000),finance=Finance(plans=listOf(rule)))

    @Test fun changingPaidDateKeepsHistoryAndSkipsCurrentMonth() {
        val paid=base.settle(day).book
        val edited=paid.replacePlan(rule,rule.copy(start="2026-02-25",amount=600),day.plusDays(1))
        assertEquals(9500L,edited.settle(day.plusDays(26)).book.assets)
        val next=edited.settle(LocalDate.of(2026,3,25))
        assertEquals(8900L,next.book.assets)
        assertEquals("管理費",next.added.single().memo)
        assertEquals(rule.id,next.book.finance.plans.single().id)
    }

    @Test fun pauseResumeAndSkipKeepPendingUntilResolved() {
        val manual=rule.copy(automatic=false)
        val b=base.copy(finance=Finance(plans=listOf(manual))).settle(day).book
        assertTrue(runCatching { b.replacePlan(manual,rule,day) }.isFailure)
        val paused=b.copy(finance=b.finance.copy(plans=listOf(manual.copy(paused=true))))
        assertEquals(day,paused.outstanding(day).single().date)
        val resumed=paused.copy(finance=b.finance.copy(plans=listOf(manual.copy(resumeOn="2026-02-20"))))
        val due=resumed.outstanding(day.plusDays(20)).first()
        assertEquals(day,due.date)
        assertEquals(9500L,resumed.pay(due,null).assets)
        assertTrue(resumed.pay(due,null,true).finance.waiting.isEmpty())
    }

    @Test fun filteredAssetReportKeepsWholeLedgerBalance() {
        val b=base.settle(day).book
        assertTrue(b.report("stat asset @其他",day).lines.contains("期末資產  "+9500L.money()))
    }

    @Test fun longTrendIncludesLastMonth() {
        assertTrue(base.report("stat trend 2015/01/01~2026/02/01",day).lines.any { it.startsWith("2026-02 ") })
    }

    @Test fun earlyReminderBelongsToFollowingCalendarDay() {
        val f=Finance(cutoff="04:00")
        assertEquals(day.plusDays(1).atTime(1,30),f.reminderAt(day,LocalTime.of(1,30)))
        assertEquals(day.atTime(20,0),f.reminderAt(day,LocalTime.of(20,0)))
    }

    @Test fun renamedCategoryDoesNotLeakIntoMemo() {
        val renamed=base.settle(day).book.moveCategory(false,"住宅","居家")
        assertEquals("管理費",renamed.finance.plans.single().memo)
        assertEquals("管理費",renamed.entries.single().memo)
    }

    @Test fun scheduleWithCategoryAndNoItem() {
        val p=schedule("每月5日 200 @居家 //網路",base,day)
        assertEquals("居家",p.category)
        assertEquals("網路",p.memo)
    }

    @Test fun oneTimeExpenseClearsZeroFlag() {
        val b=base.copy(finance=Finance(plans=listOf(rule.copy(unit="once")),noSpend=setOf(day.toString())))
        assertTrue(b.settle(day).book.finance.noSpend.isEmpty())
    }
}

package dev.teriri.ledger

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class StabilityTest {
    private val day=LocalDate.of(2026,3,10)
    private val rule=Schedule("生活",200,false,"生活",day.toString(),"month",note="網路費")
    private val base=Book(Settings(5000,3000,500),finance=Finance(plans=listOf(rule)))

    @Test fun changingFrequencyCannotChargeTwiceInTargetWeek() {
        val paid=base.settle(day).book
        val revised=paid.replacePlan(rule,rule.copy(unit="week",start="2026-03-11"),day)
        assertEquals(day.plusDays(8),revised.outstanding(day).first().date)
        assertEquals(4800L,revised.settle(day.plusDays(1)).book.assets)
        assertEquals(4600L,revised.settle(day.plusDays(8)).book.assets)
    }

    @Test fun sameDayHandledOnceCannotBecomeDeadSchedule() {
        val paid=base.settle(day).book
        assertTrue(runCatching { paid.replacePlan(rule,rule.copy(unit="once"),day) }.isFailure)
        val next=paid.replacePlan(rule,rule.copy(unit="once",start="2026-03-11"),day)
        assertEquals(4600L,next.settle(day.plusDays(1)).book.assets)
    }

    @Test fun overdueReserveIncludesPausedButNotSkippedOrIncome() {
        val manual=rule.copy(automatic=false)
        val income=manual.copy(id=java.util.UUID.randomUUID().toString(),income=true)
        val b=base.copy(finance=Finance(plans=listOf(manual,income))).settle(day.plusMonths(1)).book
        val may=day.plusMonths(2)
        assertEquals(600L,b.reserved(may))
        val paused=b.copy(finance=b.finance.copy(plans=listOf(manual.copy(paused=true),income)))
        assertEquals(400L,paused.reserved(may))
        val paid=paused.pay(paused.outstanding(may).first { !it.rule.income },null)
        assertEquals(200L,paid.reserved(may))
        val skipped=paid.pay(paid.outstanding(may).first { !it.rule.income },null,true)
        assertEquals(0L,skipped.reserved(may))
    }

    @Test fun comparisonAlignsBothEndsAndClampsMonthEnd() {
        fun comparison(scope:String)=base.report("stat compare "+scope,day.plusMonths(1)).lines.first { it.startsWith("比較基準") }
        assertEquals("比較基準  2026-02-10 ~ 2026-02-28",comparison("03/10~03/31"))
        assertEquals("比較基準  2026-02-01 ~ 2026-02-28",comparison("03/10~03/31 --full"))
        assertEquals("比較基準  2025-12-15 ~ 2025-12-15",comparison("01/15"))
    }

    @Test fun failedUploadPreservesVerifiedTimeUntilRecovery() {
        val old=DriveSettings(account="test",password="example-only",success=15)
        val failed=old.result("授權失效",false,987654321)
        assertTrue(failed.failed)
        assertEquals(15L,failed.success)
        assertTrue(failed.due(987654321))
        val fixed=failed.result("已驗證",true,987654322)
        assertFalse(fixed.failed)
        assertFalse(fixed.due(987654323))
    }
}

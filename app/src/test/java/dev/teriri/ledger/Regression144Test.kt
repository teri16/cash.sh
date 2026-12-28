package dev.teriri.ledger

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class Regression144Test {
    private val day=LocalDate.of(2026,12,28)
    private val book=Book(Settings(50000,20000,3000))

    @Test fun notesAreNotScheduleOptions() {
        val rule=schedule("每月28日 320 @訂閱 //manual lead=5 續約?",book,day)
        assertEquals(320L,rule.amount)
        assertTrue(rule.automatic)
        assertEquals(1,rule.lead)
        assertEquals("manual lead=5 續約?",rule.note)
        val variable=schedule("每月28日 電費 ? @生活 lead=3 //帳單?",book,day)
        assertNull(variable.amount)
        assertEquals(3,variable.lead)
        assertEquals("帳單?",variable.note)
        assertTrue(runCatching { schedule("每月28日 房租 100 auto manual",book,day) }.isFailure)
    }

    @Test fun paymentReadsEntireExpression() {
        val p=schedule("每月28日 電費 ?",book,day)
        assertEquals(125L,paymentValue("sub pay 1 100 + 25".split(' '),p))
        assertTrue(runCatching { paymentValue("sub pay 1 100 25".split(' '),p) }.isFailure)
    }

    @Test fun refundsReduceOriginalMemoAndNeverRankAsPurchases() {
        val e=datedEntry("100 @餐飲 //午餐",book,day)
        val refunded=book.copy(entries=listOf(e,book.refund(e,40,day)))
        val lines=refunded.report("stat top --amount",day).lines
        assertTrue("1  午餐  60" in lines)
        assertFalse(lines.any { "退款" in it })
        val next=day.plusMonths(1)
        val later=book.copy(entries=listOf(e,book.refund(e,40,next)))
        assertEquals("+40",later.summary(next).expense.expenseText())
        assertFalse(later.report("stat top",next).lines.any { it.startsWith("1  ") })
        assertTrue(later.report("stat @餐飲",next).lines.any { it.startsWith("午餐 ") })
    }

    @Test fun conflictingPendingPlansCannotBeSilentlyMerged() {
        val plan=schedule("每月28日 房租 500 manual",book,day)
        val pending=book.replacePlan(null,plan,day).settle(day).book
        val changed=book.replacePlan(null,plan.copy(amount=800),day)
        assertTrue(runCatching { changed.merge(pending,false) }.isFailure)
        assertEquals(500L,changed.merge(pending,true).outstanding(day).first().rule.amount)
    }

    @Test fun verifyEveryBackupByte() {
        val data=ByteArray(65539) { it.toByte() }
        assertTrue(data.inputStream().matchesBackup(data))
        assertFalse(data.copyOf(data.size-1).inputStream().matchesBackup(data))
        assertFalse((data+1.toByte()).inputStream().matchesBackup(data))
        assertFalse(data.copyOf().apply { this[16384]=1 }.inputStream().matchesBackup(data))
    }
}

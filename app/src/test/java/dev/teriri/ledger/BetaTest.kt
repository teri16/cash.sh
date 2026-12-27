package dev.teriri.ledger
import java.time.*
import org.junit.Assert.*
import org.junit.Test

class BetaTest {
    private val start=LocalDate.of(2027,12,31)
    private val book=Book(Settings(100000,5000,3000))
    @Test fun crossYearLeapAndRestart() {
        val rent=Schedule("租金",500,true,"收入",start.toString(),"month",anchor=31)
        val b=book.copy(finance=Finance(plans=listOf(rent)))
        val march=LocalDate.of(2028,3,31)
        val posted=b.settle(march).book
        posted.validate()
        assertEquals(listOf("2027-12-31","2028-01-31","2028-02-29","2028-03-31"),posted.entries.map {it.date})
        assertEquals(posted,posted.settle(march).book)
        val second=b.settle(march).book
        assertTrue(runCatching { posted.merge(second,false) }.isFailure)
    }
    @Test fun explicitWeekAndCutoff() {
        val f=Finance(cutoff="04:00",prefs=Prefs(week=1))
        val b=book.copy(finance=f)
        assertEquals(start,f.today(start.plusDays(1).atTime(3,59)))
        assertEquals(start.plusDays(1),f.today(start.plusDays(1).atTime(4,0)))
        assertEquals("2027-12-26",datedEntry("上週日 早餐 10",b,start).date)
        assertEquals("2027-12-27",datedEntry("本週一 早餐 10",b,start).date)
    }
    @Test fun remappingPreservesRulesAndSchedules() {
        val row=datedEntry("午餐 10",book,start)
        val plan=Schedule("晚餐",100,false,"餐飲",start.toString(),"day")
        val b=book.copy(entries=listOf(row),rules=mapOf("-午餐" to "餐飲"),
            finance=Finance(plans=listOf(plan))).moveCategory(false,"餐飲","食物")
        assertEquals("食物",b.suggest("午餐",false))
        assertEquals("食物",b.finance.plans.single().category)
        assertFalse("餐飲" in b.categories(false))
        assertEquals("",b.suggest("早餐",false))
    }
    @Test fun denseHistory() {
        val row=datedEntry("早餐 2",book,start)
        val b=book.copy(entries=List(10000) { row.copy(id=java.util.UUID(0,it.toLong()).toString()) })
        b.validate()
        assertEquals(80000L,b.assets)
        assertEquals(20000L,b.summary(start).today)
        assertEquals(10000,query(b.entries,"ls m",start).size)
    }
    @Test fun refundMergeRejectsOverpayment() {
        val original=datedEntry("早餐 200",book,start)
        val a=book.copy(entries=listOf(original))
        fun refunded()=a.copy(entries=a.entries+a.refund(original,120,start))
        assertTrue(runCatching { refunded().merge(refunded(),true) }.isFailure)
    }
}

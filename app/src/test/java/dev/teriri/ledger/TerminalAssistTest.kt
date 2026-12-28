package dev.teriri.ledger

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class TerminalAssistTest {
    private val day=LocalDate.parse("2027-01-01")
    private val empty=Book(Settings(5000,null,1000))
    private val book=empty.copy(entries=listOf("50 @餐飲 //午餐","70 @交通 //加油","+80 @薪資 //薪水").map { datedEntry(it,empty,day) })
    private val history=listOf("ls m","午餐 50 @餐飲","ls w","backup")
    private fun hint(s:String)=assist(s,book,day,history)

    @Test fun previewUsesAccountingRounding() {
        assertEquals("= 333.333333333333",hint("=1000/3").hint)
        assertEquals("支出 −334",hint("午餐 1000/3").hint)
        assertEquals("收入 +150",hint("+100+50 @薪資").hint)
        assertEquals("本筆 支出 −70",hint("30;35×2").hint)
        assertTrue(hint("=10/0").warning)
        assertTrue(hint("10/0 @餐飲").warning)
    }
    @Test fun correctionsAndCommands() {
        assertTrue(hint("satt").choices.any { it.value=="stat" })
        assertTrue(hint("sub p").choices.any { it.value=="sub pay" })
        assertTrue(hint("ls").hint.contains("ls m"))
        assertTrue(hint("ex").choices.none { it.value=="export" })
        assertTrue(hint("!").choices.none { it.value=="backup" })
        assertTrue(hint("ls 7d").hint.contains("ls m"))
    }
    @Test fun historyKeepsOriginalNumbers() {
        assertEquals(listOf(1),historyMatches(history,"餐飲 午餐").map { it.index })
        assertEquals("午餐 50 @餐飲",hint("!2").choices.single().value)
        assertEquals("ls w",hint("!W ls").choices.single().value)
        assertTrue(hint("!999").choices.isEmpty())
    }
    @Test fun optionsPreserveBatchAndDirection() {
        assertEquals("10；50 @餐飲 //午餐",fillOptions("10；50 @餐飲 //午",book,day).single().value)
        assertEquals("+10 //薪水",fillOptions("+10 //",book,day).single().value)
        assertTrue(fillOptions("10 @餐",book,day).any { it.value=="10 @餐飲" })
        assertTrue(fillOptions("ls m @",book,day).isEmpty())
        assertTrue(fillOptions("50 @交通 //午",book,day).isEmpty())
    }
}

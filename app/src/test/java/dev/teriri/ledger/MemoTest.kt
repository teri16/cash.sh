package dev.teriri.ledger

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class MemoTest {
    private val day=LocalDate.of(2026,12,27)
    private val book=Book(Settings(5000,2000,500))
    private fun entry(text:String)=datedEntry(text,book,day)
    @Test fun firstMemoRequiresConfirmation() {
        val row=entry("午餐 120")
        assertEquals("餐飲",row.category)
        assertTrue(book.needsCategory(row,"午餐 120"))
        val saved=row.asCategoryEntry()
        assertEquals("午餐",saved.note)
        assertEquals("",saved.item)
        val known=book.copy(entries=listOf(saved.copy(category="生活")))
        assertEquals("生活",datedEntry("120 //午餐",known,day).category)
        assertFalse(known.needsCategory(row,"午餐 120"))
        assertTrue(known.needsCategory(entry("午餐外送 80"),"午餐外送 80"))
        assertNull(known.confirmedCategory("午餐",true))
    }
    @Test fun categoryOnlyOrExplicit() {
        val cmd="120 @餐飲 //麵店"
        assertFalse(book.needsCategory(entry(cmd),cmd))
        assertEquals("麵店",entry(cmd).memo)
        val row=entry("120 @餐飲").asCategoryEntry()
        assertEquals("",row.memo)
        book.copy(entries=listOf(row)).validate()
        assertTrue(book.needsCategory(entry("120"),"120"))
    }
    @Test fun suggestionsByFrequencyAndDirection() {
        val rows=listOf("100 @交通 //公車","50 @餐飲 //咖啡","60 @餐飲 //早餐","55 @餐飲 //咖啡","+200 @獎金 //加班")
            .map { entry(it).asCategoryEntry() }
        val b=book.copy(entries=rows)
        assertEquals("餐飲",b.frequentCategories(false).first())
        assertEquals(listOf("咖啡","早餐"),b.frequentNotes(false,"餐飲"))
        assertEquals(listOf("加班"),b.frequentNotes(true,""))
        assertEquals("午餐 · 聚會",entry("午餐 100 //聚會").memo)
    }
    @Test fun legacyShortcutsAreSafe() {
        val keys=listOf("backup","restore","undo","redo","drive","export")
        book.copy(toolbar=keys).validate()
        assertTrue(activeKeys(keys).contains("clear"))
        assertEquals(listOf("set","home"),activeKeys(keys+listOf("set","home")))
        assertTrue(availableKeys.none { it in keys })
    }
}

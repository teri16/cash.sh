package dev.teriri.ledger

import org.junit.Test
import org.junit.Assert.*
import java.time.LocalDate
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

class ReportTest {
    val today=LocalDate.of(2026,12,20)
    val base=Book(Settings(10000,5000,1000))
    val rows=listOf("午餐 3000","+5000 薪水","上個月15號 咖啡 50","上個月20號 飲料 65","上個月21號 午餐 80")
        .map { datedEntry(it,base,today) }
    val book=base.copy(entries=rows)
    @Test fun periods() {
        assertEquals(20L,book.report("stat",today).span.days)
        assertEquals(1L,book.report("stat w",today).span.days)
        assertEquals(5,book.report("stat q",today).rows.size)
        assertEquals(2,book.report("stat 11/15~11/20",today).rows.size)
        assertTrue("上月支出  115" in book.report("stat compare",today).lines)
        assertTrue("上月支出  195" in book.report("stat compare --full",today).lines)
        assertTrue("儲蓄率  40.0%" in book.report("stat",today).lines)
        assertTrue("日均消費  150" in book.report("stat",today).lines)
        assertTrue("儲蓄率  N/A" in book.report("stat 2026/11",today).lines)
    }
    @Test fun output() {
        val report=base.copy(entries=listOf(rows.first().copy(item="=SUM(A1)",note="<a&b>"))).report("stat",today)
        fun bytes(format:String)=ByteArrayOutputStream().also { report.write(format,it) }.toByteArray()
        assertTrue(String(bytes("csv")).contains("'=SUM"))
        assertTrue(String(bytes("txt")).contains("支出"))
        val files=mutableListOf<String>()
        ZipInputStream(bytes("xlsx").inputStream()).use { zip ->
            while(true) {
                val file=zip.nextEntry ?: break
                files.add(file.name)
                val xml=zip.readBytes()
                DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.inputStream())
                if(file.name.endsWith("sheet2.xml")) {
                    assertTrue(String(xml).contains("&lt;a&amp;b&gt;"))
                    assertTrue(String(xml).contains("<v>-3000</v>"))
                }
            }
        }
        assertEquals(6,files.size)
    }
}

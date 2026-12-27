package dev.teriri.ledger

import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private fun safeCsv(value:String):String {
    val prefix=if(value.trimStart().firstOrNull() in listOf('=','+','-','@')) "'" else ""
    return "\""+prefix+value.replace("\"","\"\"")+"\""
}

private fun String.xml()=filter { it.code>=32 || it in "\t\r\n" }
    .replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")

private fun Report.table():Sequence<List<Any>> = sequence {
    yield(listOf("帳務日期","時間","品項","分類","類型","金額 TWD","定期","備註"))
    for(row in rows) yield(listOf(row.date,row.time.substring(11,16),row.item,row.category,
        when { row.refundOf!=null -> "退款"; row.income -> "收入"; else -> "支出" },
        row.delta,if(row.recurring) "是" else "否",row.note))
}

fun Report.write(format:String, output:OutputStream) {
    when(format) {
        "txt" -> output.bufferedWriter().use { writer ->
            writer.write(lines.joinToString("\r\n")+"\r\n\r\n")
            rows.forEach { writer.write(it.date+"  "+it.line()+"  "+it.note+"\r\n") }
        }
        "csv" -> output.bufferedWriter().use { writer ->
            writer.write("\uFEFF")
            table().forEach { row ->
                writer.write(row.joinToString(",") { if(it is Long) it.toString() else safeCsv(it.toString()) }+"\r\n")
            }
        }
        "xlsx" -> ZipOutputStream(output).use { zip ->
            val schema="http://schemas.openxmlformats.org"
            val sheet="$schema/spreadsheetml/2006/main"
            val rel="$schema/officeDocument/2006/relationships"
            val packageRel="$schema/package/2006/relationships"
            val mime="application/vnd.openxmlformats-officedocument.spreadsheetml"
            fun start(name:String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write("""<?xml version="1.0" encoding="UTF-8"?>""".toByteArray())
            }
            fun file(name:String,text:String) {
                start(name)
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
            file("[Content_Types].xml","""<Types xmlns="$schema/package/2006/content-types">
              <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
              <Default Extension="xml" ContentType="application/xml"/>
              <Override PartName="/xl/workbook.xml" ContentType="$mime.sheet.main+xml"/>
              <Override PartName="/xl/worksheets/sheet1.xml" ContentType="$mime.worksheet+xml"/>
              <Override PartName="/xl/worksheets/sheet2.xml" ContentType="$mime.worksheet+xml"/>
            </Types>""")
            file("_rels/.rels","""<Relationships xmlns="$packageRel"><Relationship Id="rId1" Type="$rel/officeDocument" Target="xl/workbook.xml"/></Relationships>""")
            file("xl/workbook.xml","""<workbook xmlns="$sheet" xmlns:r="$rel"><sheets>
                <sheet name="報表" sheetId="1" r:id="rId1"/><sheet name="交易明細" sheetId="2" r:id="rId2"/>
            </sheets></workbook>""")
            file("xl/_rels/workbook.xml.rels","""<Relationships xmlns="$packageRel">
                <Relationship Id="rId1" Type="$rel/worksheet" Target="worksheets/sheet1.xml"/>
                <Relationship Id="rId2" Type="$rel/worksheet" Target="worksheets/sheet2.xml"/>
            </Relationships>""")
            fun worksheet(number:Int, data:Sequence<List<Any>>) {
                start("xl/worksheets/sheet$number.xml")
                val writer=zip.bufferedWriter()
                val width=if(number==1) 58 else 20
                writer.write("""<worksheet xmlns="$sheet"><cols><col min="1" max="8" width="$width" customWidth="1"/></cols><sheetData>""")
                data.forEachIndexed { i,row ->
                    writer.write("""<row r="${i+1}">""")
                    row.forEachIndexed { j,value ->
                        val ref=('A'+j).toString()+(i+1)
                        if(value is Long) writer.write("""<c r="$ref"><v>$value</v></c>""")
                        else writer.write("""<c r="$ref" t="inlineStr"><is><t xml:space="preserve">${value.toString().xml()}</t></is></c>""")
                    }
                    writer.write("</row>")
                }
                writer.write("</sheetData></worksheet>")
                writer.flush()
                zip.closeEntry()
            }
            worksheet(1,lines.asSequence().map { listOf(it) })
            worksheet(2,table())
        }
        else -> error("不支援此格式")
    }
}

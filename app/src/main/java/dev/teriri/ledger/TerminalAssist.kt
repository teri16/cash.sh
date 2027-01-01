package dev.teriri.ledger

import java.time.LocalDate

internal data class Completion(val label:String,val value:String=label)
internal data class Assist(val hint:String="",val choices:List<Completion> = emptyList(),val warning:Boolean=false)

private val syntax=mapOf(
    "ls" to "ls m @餐飲 · 查詢本月餐飲",
    "find" to "find 關鍵字 -m · 限本月",
    "stat" to "stat top / trend / compare / cat",
    "sub" to "sub · 管理定期扣款　sub pay 編號 金額",
    "refund" to "refund 編號 金額",
    "edit" to "edit 編號 金額 @分類 //備註",
    "rm" to "rm 編號 · 可用 1~3 指定範圍",
    "history" to "history 關鍵字 · 搜尋歷史",
    "add" to "add 金額 @分類 //備註",
    "alias" to "alias 簡稱 指令",
    "asset" to "asset invest / debt 名稱 餘額 · asset list / values",
    "budget" to "budget set 金額 · budget cat 分類 金額 · budget goal 金額",
    "set" to "set · 開啟設定"
)
private val completions=(commands+listOf("sub all","sub pay","sub skip","sub pause","sub resume","sub history"))
    .filterNot { it.substringBefore(' ') in hiddenKeys }.distinct()

internal fun historyMatches(history:List<String>,query:String):List<IndexedValue<String>> {
    val terms=query.trim().split(SPACES)
    return history.withIndex().filter { (_,cmd) -> terms.all { cmd.contains(it,true) } }
}

private fun near(a:String,b:String):Boolean {
    if(kotlin.math.abs(a.length-b.length)>1) return false
    val i=a.indices.firstOrNull { it>=b.length || a[it]!=b[it] } ?: a.length
    if(a.length!=b.length) return if(a.length>b.length) a.removeRange(i,i+1)==b else b.removeRange(i,i+1)==a
    if(i==a.length) return false
    return a.substring(i+1)==b.substring(i+1) || (i+1<a.length && a[i]==b[i+1] &&
        a[i+1]==b[i] && a.substring(i+2)==b.substring(i+2))
}

internal fun assist(input:String,book:Book,day:LocalDate,history:List<String>):Assist {
    val raw=input.trimStart()
    if(raw.isEmpty() || raw.length>1200) return Assist()
    if(raw.startsWith("!")) {
        val q=raw.drop(1).trim()
        val hits=when {
            q=="!" -> history.take(1).withIndex().toList()
            q.toIntOrNull()!=null -> history.withIndex().filter { it.index+1==q.toInt() }
            else -> historyMatches(history,q)
        }
        return Assist(if(hits.isEmpty()) "找不到歷史指令" else "點選帶入，不會立即執行",
            hits.filterNot { it.value.substringBefore(' ') in hiddenKeys }.take(6).map { Completion("#${it.index+1} "+it.value.take(36),it.value) })
    }
    if(raw.startsWith('=')) {
        val expr=raw.drop(1).trim()
        if(expr.isEmpty()) return Assist("= 算式 · 只計算，不入帳")
        return try { Assist("= "+Calculator(expr).display()) }
        catch(e:IllegalArgumentException) { Assist(if(expr.last() in "+-*/×÷(") "請繼續輸入算式" else e.message.orEmpty(),warning=true) }
    }
    val verb=raw.substringBefore(' ')
    // 無別名時直接重用常數表：不再每次按鍵配置合併清單並 distinct。
    val options=if(book.aliases.isEmpty()) completions
        else (completions+book.aliases.keys.filterNot { it in hiddenKeys }).distinct()
    // 單趟走訪、湊滿 8 個即停，取代 filter→take→map 的三份中間清單。
    val choices=ArrayList<Completion>(8)
    for(option in options) {
        if(choices.size==8) break
        if(option.startsWith(raw,true) && option!=raw) choices.add(Completion(option))
    }
    if(choices.isNotEmpty() || (verb in reserved && verb!="add") || verb in book.aliases.keys)
        return Assist(syntax[verb].orEmpty(),choices)
    if(verb.length in 3..16 && verb.all { it in 'a'..'z' || it in 'A'..'Z' } && verb!="add" && raw.none { it.isDigit() }) {
        // lowercase 提出迴圈外，不再每個選項重新配置字串。
        val lower=verb.lowercase()
        val close=options.filter { ' ' !in it && near(lower,it) }.take(3)
        if(close.isNotEmpty()) return Assist("是否要輸入",close.map { Completion(it,it+raw.removePrefix(verb)) })
    }
    val start=raw.indexOfLast { it==';' || it=='；' }+1
    val part=raw.substring(start).trimStart()
    if(part.none { it.isDigit() }) return Assist(syntax[verb].orEmpty())
    // Preview never reads transaction history to infer a category.
    val minimal=Book(book.settings,finance=Finance(prefs=book.finance.prefs))
    val row=try { datedEntry(part,minimal,day) } catch(e:Exception) {
        return if(e is IllegalArgumentException && e.message in listOf("不能除以零","缺少右括號","金額須為正數且不超過 12 位"))
            Assist(e.message.orEmpty(),warning=true) else Assist()
    }
    val hint=(if(start>0) "本筆 " else "")+(if(row.income) "收入 +" else "支出 −")+row.amount.money()
    return Assist(hint)
}

internal fun fillOptions(input:String,book:Book,day:LocalDate):List<Completion> {
    val start=input.indexOfLast { it==';' || it=='；' }+1
    val line=input.substring(start).trimStart()
    val note="//" in line
    val marker=if(note) "//" else "@"
    if(marker !in line || line.startsWith("=")) return emptyList()
    val base=line.substringBefore(marker).trimEnd()
    if(base.substringBefore(' ') in reserved && !base.startsWith("add ")) return emptyList()
    val row=runCatching { datedEntry(base,Book(book.settings,finance=Finance(prefs=book.finance.prefs)),day) }.getOrNull()
        ?: return emptyList()
    val category=base.substringAfter('@',"").trim()
    val names=if(note) book.frequentNotes(row.income,category) else book.frequentCategories(row.income)
    val prefix=input.substringBeforeLast(line)+base+" "+marker
    val typed=line.substringAfter(marker).trim()
    return names.asSequence().filter { it.contains(typed,true) && it!=typed && ';' !in it && '；' !in it && (prefix+it).length<=1200 }
        .take(8).map { Completion(marker+it,prefix+it) }.toList()
}

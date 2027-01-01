package dev.teriri.ledger

import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.util.UUID

const val MAX_AMOUNT = 999_999_999_999L
fun checkInput(ok: Boolean, message: String) {
    if (!ok) throw IllegalArgumentException(message)
}

@Serializable @Entity(tableName = "ledger_settings")
data class Settings(
    val opening: Long,
    val budget: Long?,
    val limit: Long,
    val ledgerId: String = UUID.randomUUID().toString(),
    val currency: String = "TWD",
    @PrimaryKey val slot: Int = 1
)

@Serializable @Entity(tableName = "transactions")
data class Entry(
    val item: String,
    val amount: Long,
    val income: Boolean,
    val category: String,
    val expression: String,
    val note: String,
    val time: String,
    val ledgerId: String,
    val currency: String = "TWD",
    val date: String = time.take(10),
    val refundOf:String?=null, val scheduleKey:String?=null,
    @androidx.room.ColumnInfo(defaultValue="0") val recurring:Boolean=false,
    @PrimaryKey val id: String = UUID.randomUUID().toString()
) {
    val delta get() = if (income) amount else -amount
}

@Serializable
data class Book(val settings: Settings, val entries: List<Entry> = emptyList(), val version: Int = 1,
                val aliases: Map<String,String> = emptyMap(),
                val rules: Map<String,String> = emptyMap(), val toolbar:List<String> = emptyList(), val finance:Finance=Finance()) {
    val assets get() = entries.fold(finance.corrections.fold(settings.opening) { sum, a -> Math.addExact(sum,a.delta) }) { sum, e -> Math.addExact(sum, e.delta) }

    // fresh 只驗證本次寫入的交易；null 為全量驗證。已落盤的交易在寫入時已驗證過。
    fun validate(fresh:Set<String>?=null) {
        val s = settings
        checkInput(version == 1 && s.slot == 1 && s.currency == "TWD" &&
            s.opening in 0..MAX_AMOUNT && s.limit in 1..MAX_AMOUNT &&
            (s.budget == null || s.budget in 1..MAX_AMOUNT), "帳本設定無效")
        checkInput(toolbar.size<=availableKeys.size+hiddenKeys.size && toolbar.all { it in availableKeys || it in hiddenKeys }, "快捷列設定無效")
        checkInput(rules.all { it.key.length in 2..65 && it.value.length in 1..32 }, "分類規則無效")
        UUID.fromString(s.ledgerId)
        checkInput(aliases.size <= 100 && aliases.all { validAlias(it.key,it.value,existing=true) }, "別名無效")
        checkInput(entries.size <= 500000,"帳目過多")
        // 單遍迴圈：索引、排程鍵收集、退款分組與餘額累加一次完成，不再重複全表掃描。
        val indexed=HashMap<String,Entry>(entries.size)
        val scheduled=mutableListOf<String>()
        val refunds=linkedMapOf<String,MutableList<Entry>>()
        var balance=finance.corrections.fold(s.opening) { sum,a -> Math.addExact(sum,a.delta) }
        for (e in entries) {
            checkInput(indexed.put(e.id,e)==null,"帳目重複")
            e.scheduleKey?.let { scheduled.add(it) }
            e.refundOf?.let { refunds.getOrPut(it) { mutableListOf() }.add(e) }
            balance=Math.addExact(balance,e.delta)
            if(fresh!=null && e.id !in fresh) continue
            UUID.fromString(e.id)
            LocalDateTime.parse(e.time)
            LocalDate.parse(e.date)
            checkInput(e.ledgerId == s.ledgerId && e.currency == s.currency &&
                e.amount in 1..MAX_AMOUNT && e.item.length <= 64 &&
                e.category.isNotBlank() && e.category.length <= 32 && e.note.length <= 324 &&
                e.expression.length <= 128, "帳目格式或金額無效")
        }
        finance.validate()
        checkInput(scheduled.toSet().size==scheduled.size && scheduled.all { it in finance.handled },"預定交易重複或未結算")
        refunds.forEach { (id,rs) ->
            val original=indexed[id]
            checkInput(original!=null && !original.income && rs.all { it.income } &&
                rs.sumOf { it.amount }<=original.amount,"請先處理關聯退款")
        }
        finance.portfolio().net(balance)
        checkInput(balance >= 0, "資產不足，交易未執行")
    }

    fun summary(day: LocalDate): Summary {
        val month = YearMonth.from(day).toString()
        val date=day.toString()
        var balance=finance.corrections.fold(settings.opening) { sum,a -> Math.addExact(sum,a.delta) }
        var income=0L
        var expense=0L
        var today=0L
        var scheduled=0L
        for(row in entries) {
            balance=Math.addExact(balance,row.delta)
            if(!row.date.startsWith(month)) continue
            income+=row.netIncome
            expense+=row.netExpense
            if(row.date==date) {
                if(row.recurring) scheduled+=row.netExpense else today+=row.netExpense
            }
        }
        return Summary(balance,income,expense,today,scheduled)
    }
}

data class Summary(val assets: Long, val income: Long, val expense: Long, val today: Long,val scheduled:Long=0)

val expenseCategories = listOf("餐飲","交通","生活","購物","娛樂","訂閱","醫療","教育","旅行","人情","其他")
val incomeCategories = listOf("薪資","獎金","利息","其他")
private val known = mapOf("早餐" to "餐飲", "午餐" to "餐飲", "晚餐" to "餐飲",
    "宵夜" to "餐飲", "飲料" to "餐飲", "咖啡" to "餐飲", "房租" to "生活",
    "加油" to "交通", "捷運" to "交通", "薪水" to "薪資")

fun Book.suggest(item: String, income: Boolean): String {
    if(item.isBlank()) return ""
    val options = if (income) finance.prefs.incomeOptions else finance.prefs.categories
    val prefix=if(income) "+" else "-"
    options.firstOrNull { it==item }?.let { return it }
    rules[prefix+item]?.let { return it }
    // 單遍反向掃描：同時收集第一個確切與第一個部分比對，不再兩趟走訪序列。
    var exact:String?=null
    var partial:String?=null
    for(row in entries.asReversed()) {
        if(row.income!=income || row.refundOf!=null || row.memo.isBlank()) continue
        if(exact==null && row.memo==item) exact=row.category
        if(partial==null && item.contains(row.memo)) partial=row.category
    }
    if(exact!=null) return exact
    known[item]?.takeIf { it in options }?.let { return it }
    // 手動掃描取最長規則鍵，取代 filter＋maxByOrNull 的中間清單配置。
    var bestKey:String?=null
    var bestValue:String?=null
    for((k,v) in rules) {
        if(!k.startsWith(prefix) || !item.contains(k.drop(1))) continue
        if(bestKey==null || k.length>bestKey.length) { bestKey=k; bestValue=v }
    }
    if(bestValue!=null) return bestValue
    if(partial!=null) return partial
    for((k,v) in known) if(v in options && item.contains(k)) return v
    return ""
}

// 單遍共用：出現順序的分類清單＋每類計數，categories() 與 frequentCategories() 共享。
internal fun Book.categoryCounts(income:Boolean):Pair<List<String>,Map<String,Int>> {
    val counts=hashMapOf<String,Int>()
    val seen=linkedSetOf<String>()
    for(row in entries) if(row.income==income && row.refundOf==null) {
        counts[row.category]=counts.getOrDefault(row.category,0)+1
        seen.add(row.category)
    }
    val prefix=if(income) "+" else "-"
    val all=((if(income) finance.prefs.incomeOptions else finance.prefs.categories)+seen+
        finance.plans.filter { it.income==income }.map { it.category }+
        rules.filterKeys { it.startsWith(prefix) }.values).distinct()
    return all to counts
}

fun Book.categories(income:Boolean):List<String> = categoryCounts(income).first

fun Book.moveCategory(income:Boolean,from:String,to:String):Book {
    val options=categories(income)
    checkInput(from in options && from!=to && to.isNotBlank() && to.length<=32,"請指定原分類與不同的替代分類")
    val moved=options.map { if(it==from) to else it }.distinct()
    val prefix=if(income) "+" else "-"
    val oldKey=prefix+from
    val newKey=prefix+to
    val original=finance.prefs
    val tint=original.categoryTint.toMutableMap()
    tint.remove(oldKey)?.let { if(newKey !in tint) tint[newKey]=it }
    val next=original.copy(categoryOrder=original.categoryOrder.map { if(it==oldKey) newKey else it }.distinct(),categoryTint=tint)
    val prefs=if(income) next.copy(incomeOptions=moved) else next.copy(categories=moved)
    val updated=entries.map { it.remapCategory(income,from,to) }
    val plans=finance.plans.map { if(it.income==income && it.category==from) it.copy(category=to,item=if(it.item==from) to else it.item) else it }
    val learned=rules.mapValues { (key,value) ->
        if(key.startsWith(if(income) "+" else "-") && value==from) to else value
    }
    val caps=finance.categoryCaps
    val renamed=if(income || from !in caps) caps else {
        checkInput(to !in caps,"兩個分類都有預算，請先停用其中一個分類上限")
        (caps-from)+(to to caps.getValue(from))
    }
    return copy(entries=updated,rules=learned,finance=finance.copy(prefs=prefs,plans=plans,categoryCaps=renamed)).also { it.validate() }
}

fun Entry.remapCategory(isIncome:Boolean,from:String,to:String):Entry {
    if((income && refundOf==null)!=isIncome || category!=from) return this
    return copy(category=to,item=if(item==from) "" else item)
}

// Older records keep their original fields until the user edits them.
val Entry.memo:String get()=when {
    item.isBlank() || item==category || item==note -> note.ifBlank { "" }
    note.isBlank() -> item
    else -> "$item · $note"
}

fun Entry.asCategoryEntry()=copy(item="",note=memo)

fun Book.frequentCategories(income:Boolean):List<String> {
    val (all,counts)=categoryCounts(income)
    val prefix=if(income) "+" else "-"
    val order=finance.prefs.categoryOrder.withIndex().associate { it.value to it.index }
    return all.sortedWith(compareBy<String> { order[prefix+it] ?: Int.MAX_VALUE }
        .thenByDescending { counts[it] ?: 0 })
}

fun Book.frequentNotes(income:Boolean,category:String):List<String> {
    val prefix=if(income) "+" else "-"
    val prefs=finance.prefs
    val pins=prefs.pinnedNotes.withIndex().associate { it.value to it.index }
    // 每筆備註只串接一次 prefix；排序不再於每次比較時重新串接字串。
    return entries.asReversed().asSequence().filter { it.income==income && it.refundOf==null &&
        (category.isBlank() || it.category==category.trim()) }
        .map { it.memo }.filter { it.isNotBlank() }.groupingBy { it }.eachCount()
        .entries.filterNot { prefix+it.key in prefs.hiddenNotes }
        .map { Triple(it.key,prefix+it.key,it.value) }
        .sortedWith(compareBy<Triple<String,String,Int>> { pins[it.second] ?: Int.MAX_VALUE }.thenByDescending { it.third })
        .take(prefs.quick)
        .map { it.first }
        .toList()
}

fun Book.confirmedCategory(memo:String,income:Boolean):String? {
    if(memo.isBlank()) return null
    return rules[(if(income) "+" else "-")+memo] ?: entries.asReversed()
        .firstOrNull { it.income==income && it.refundOf==null && it.memo==memo }?.category
}

fun Book.needsCategory(row:Entry,raw:String):Boolean {
    if(row.category.isBlank()) return true
    val text=raw.substringBefore("//")
    if('@' in text || explicitCategoryFlag.containsMatchIn(text)) return false
    return row.memo.isNotBlank() && confirmedCategory(row.memo,row.income)==null
}

private val duplicateWindow=java.time.Duration.ofMinutes(2)
private val explicitCategoryFlag=Regex("""\s-c\s+\S+""")

internal fun duplicateSources(existing:List<Entry>,rows:List<Entry?>):Map<Int,String> {
    val matches=mutableMapOf<Int,String>()
    val pending=rows.indices.filter { rows[it]!=null && rows[it]?.refundOf==null }
        .groupBy { rows[it]!!.date }
    if(pending.isEmpty()) return matches
    // 時間字串每筆只解析一次；resembles() 直接比较已解析的 LocalTime，避免逐對比較重複 parse。
    val times=rows.map { it?.let { row -> LocalDateTime.parse(row.time) } }
    for(previous in existing.asReversed()) {
        val indices=pending[previous.date] ?: continue
        val previousTime=LocalDateTime.parse(previous.time)
        for(i in indices) {
            val row=rows[i]!!
            if(i !in matches && resembles(previous,previousTime,row,times[i]!!))
                matches[i]="帳本已有 "+previous.date+" "+previous.time.substring(11,16)
        }
    }
    rows.forEachIndexed { i,row ->
        if(row!=null && i !in matches) {
            val earlier=(0 until i).firstOrNull { j ->
                val other=rows[j] ?: return@firstOrNull false
                resembles(row,times[i]!!,other,times[j]!!)
            }
            if(earlier!=null) matches[i]="與本批第 ${earlier+1} 筆相同"
        }
    }
    return matches
}

fun Entry.resembles(other:Entry):Boolean =
    resembles(this,LocalDateTime.parse(time),other,LocalDateTime.parse(other.time))

// 檢查條件對稱；熱路徑呼叫端自帶已解析的時間戳，免去每次比較各 parse 一次。
internal fun resembles(a:Entry,aTime:LocalDateTime,b:Entry,bTime:LocalDateTime):Boolean {
    if(a.id==b.id || a.date!=b.date || a.amount!=b.amount || a.income!=b.income ||
        a.category!=b.category || a.refundOf!=null || b.refundOf!=null || a.memo!=b.memo) return false
    return java.time.Duration.between(aTime,bTime).abs()<=duplicateWindow
}

fun Long.expenseText()=if(this<0) "+"+(-this).money() else "−"+money()

internal fun Book.auditSummary():String {
    validate()
    val examples=mutableListOf<String>()
    var dates=0
    var deleted=0
    var refunds=0
    for(row in entries) {
        val mismatch=row.date!=row.time.take(10)
        val removed=row.id in finance.deleted
        if(mismatch) dates++
        if(removed) deleted++
        if((mismatch || removed) && examples.size<10) {
            val reason=listOfNotNull(if(mismatch) "時間 "+row.time.take(10) else null,if(removed) "已標刪除" else null)
            examples.add(row.date+" "+row.category+" "+row.delta.money()+" · "+reason.joinToString("、"))
        }
        if(row.refundOf!=null) refunds++
    }
    val plans=finance.plans.mapTo(hashSetOf()) { it.id }
    val pending=finance.waiting.keys.count { it.substringBefore('@') !in plans || it in finance.handled }
    val issues=listOf("日期與時間不一致" to dates,"已刪除清單仍有交易" to deleted,"待付款排程異常" to pending)
        .filter { it.second>0 }
    return buildString {
        appendLine(if(issues.isEmpty()) "✓ 帳本資料檢查通過" else "請核對下列帳本紀錄")
        appendLine("交易 ${entries.size} 筆 · 含退款 $refunds 筆")
        appendLine("排程 ${plans.size} 筆 · 估值 ${finance.valuations.size} 筆")
        for((label,count) in issues) appendLine("$label $count 筆")
        if(examples.isNotEmpty()) {
            appendLine("異常交易（最多 10 筆）")
            examples.forEach { appendLine(it) }
            appendLine("ls audit 查看全部 · edit 編號 核對後儲存")
        }
        append("僅檢查目前帳本，不會修改資料或驗證外部備份。")
    }
}

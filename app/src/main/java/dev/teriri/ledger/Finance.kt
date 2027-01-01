package dev.teriri.ledger

import java.time.*
import java.util.UUID
import kotlinx.serialization.Serializable

@Serializable
data class Adjustment(val date:String, val delta:Long, val note:String, val id:String = UUID.randomUUID().toString())

@Serializable
data class Schedule(
    val item:String, val amount:Long?, val income:Boolean, val category:String,
    val start:String, val unit:String, val step:Int=1, val anchor:Int=0,
    val end:String?=null, val automatic:Boolean=true, val lead:Int=1, val note:String="",
    val id:String=UUID.randomUUID().toString(), val paused:Boolean=false,
    val resumeOn:String?=null, val cancelled:Boolean=false
) {
    // 日期字串每实例只解析一次；validate() 與 dates() 共用同一份結果。
    val startDay by lazy { LocalDate.parse(start) }
    val endDay by lazy { end?.let { LocalDate.parse(it) } }
    val resumeDay by lazy { resumeOn?.let { LocalDate.parse(it) } }
    fun validate() {
        UUID.fromString(id)
        checkInput(unit in listOf("once","day","week","month","year") && step in 1..365 &&
            anchor in 0..31 && lead in 0..365 && item.isNotBlank() && item.length<=64 &&
            category.isNotBlank() && category.length<=32 && note.length<=256 &&
            (amount==null || amount in 1..MAX_AMOUNT),"排程資料有誤")
        val e=endDay
        checkInput(e==null || e>=startDay,"結束日不得早於開始日")
        resumeDay
    }

    fun dates(from:LocalDate, through:LocalDate):Sequence<LocalDate> = sequence {
        if(paused || cancelled) return@sequence
        val min=maxOf(from,startDay,resumeDay ?: startDay)
        val last=minOf(through,endDay ?: through)
        if(last<min) return@sequence
        if(unit=="once") { if(startDay in min..last) yield(startDay); return@sequence }
        val interval=when(unit) {
            "day" -> java.time.temporal.ChronoUnit.DAYS
            "week" -> java.time.temporal.ChronoUnit.WEEKS
            "month" -> java.time.temporal.ChronoUnit.MONTHS
            else -> java.time.temporal.ChronoUnit.YEARS
        }
        var offset=(interval.between(startDay,min)/step).coerceAtLeast(0)*step
        while(true) {
            val base=startDay.plus(offset,interval)
            val due=if(unit=="month"||unit=="year") base.withDayOfMonth(
                (anchor.takeIf { it>0 } ?: startDay.dayOfMonth).coerceAtMost(base.lengthOfMonth())) else base
            if(due>last) break
            if(due>=min) yield(due)
            offset+=step
        }
    }
    // memo 每次存取都重建清單並 filter＋distinct＋join；同一排程實體只算一次。
    val memo by lazy { listOf(item.takeUnless { it==category }.orEmpty(),note).filter(String::isNotBlank).distinct().joinToString(" · ") }
    fun text() = memo.ifBlank { category }+"  "+(if(income) "+" else "−")+(amount?.money() ?: "?")
}

// 預設警告門檻只建一次；Finance 構造不再配置。
private val defaultThresholds=listOf(70,90,100)

@Serializable
data class Finance(
    val plans:List<Schedule> = emptyList(),
    val handled:Set<String> = emptySet(),
    val waiting:Map<String,String> = emptyMap(),
    val corrections:List<Adjustment> = emptyList(),
    val budgets:Map<String,Long?> = emptyMap(),
    val thresholds:List<Int> = defaultThresholds,
    val warned:Set<String> = emptySet(),
    val cutoff:String="00:00",
    val reminded:Set<String> = emptySet(),
    val lastReport:String="",
    val noSpend:Set<String> = emptySet(),
    val prefs:Prefs=Prefs(),
    val deleted:Set<String> = emptySet(),
    val valuations:List<Valuation> = emptyList(),
    val categoryCaps:Map<String,Long> = emptyMap(),
    val savingGoal:Long=0
) {
    fun today(now:LocalDateTime=LocalDateTime.now()):LocalDate =
        now.toLocalDate().minusDays(if(now.toLocalTime()<LocalTime.parse(cutoff)) 1 else 0)

    fun validate() {
        prefs.validate()
        checkInput(savingGoal in 0..MAX_AMOUNT && categoryCaps.size<=100,"預算目標無效")
        categoryCaps.forEach { (name,amount) -> checkInput(amount>0,"分類上限無效"); withCap(name,amount) }
        checkInput(valuations.size<=5000 && valuations.distinctBy { it.key }.size==valuations.size,"估值重複或過多")
        valuations.forEach { it.validate() }
        deleted.forEach { UUID.fromString(it) }
        LocalTime.parse(cutoff)
        plans.forEach { it.validate() }
        checkInput(plans.distinctBy { it.id }.size==plans.size && plans.size<=1000,"排程重複或過多")
        waiting.keys.forEach { key -> checkInput(key.contains('@'),"待處理排程格式有誤"); LocalDate.parse(key.substringAfter('@')) }
        noSpend.forEach { LocalDate.parse(it) }
        checkInput(corrections.distinctBy { it.id }.size==corrections.size,"資產校正重複")
        corrections.forEach { LocalDate.parse(it.date); UUID.fromString(it.id) }
        budgets.forEach { (m,v) -> YearMonth.parse(m); checkInput(v==null || v in 1..MAX_AMOUNT,"預算不正確") }
        checkInput(thresholds.all { it in 1..1000 },"警告比例不正確")
    }
}

data class Due(val rule:Schedule,val date:LocalDate) {
    // key construction-time concatenation only once; repeated lookups no longer re-splice the string.
    val key=rule.id+"@"+date
    fun entry(book:Book,amount:Long):Entry {
        val at=date.atStartOfDay().toString()
        return Entry(rule.item.takeUnless { it==rule.category }.orEmpty(),amount,rule.income,rule.category,amount.toString(),rule.note,at,
            book.settings.ledgerId,scheduleKey=key,recurring=rule.unit!="once")
    }
}

fun Book.budget(day:LocalDate):Long? {
    val month=YearMonth.from(day).toString()
    val key=finance.budgets.keys.filter { it<=month }.maxOrNull()
    return if(key==null) settings.budget else finance.budgets[key]
}

fun Book.due(from:LocalDate,through:LocalDate):List<Due> {
    val pending=finance.waiting.keys.groupBy { it.substringBefore('@') }
    // ISO 日期字串的字典序即時間序；先以字串範圍過濾再解析，避免解析範圍外日期。
    val fromStr=from.toString()
    val throughStr=through.toString()
    return finance.plans.filterNot { it.cancelled }.flatMap { plan ->
        val waits=pending[plan.id].orEmpty().asSequence().map { it.substringAfter('@') }
            .filter { it in fromStr..throughStr }.map { LocalDate.parse(it) }.toList()
        (plan.dates(from,through)+waits).distinct().map { Due(plan,it) }.filter { it.key !in finance.handled }.toList()
    }.sortedWith(compareBy<Due> { it.date }.thenByDescending { it.rule.income })
}

fun Book.reserved(day:LocalDate)=reservedByCategory(day).values.sum()

internal fun Book.reservedByCategory(day:LocalDate):Map<String,Long> {
    val first=day.withDayOfMonth(1)
    val totals=mutableMapOf<String,Long>()
    fun reserve(plan:Schedule) {
        if(plan.income || plan.unit=="once" || plan.cancelled) return
        val amount=plan.amount ?: return
        totals[plan.category]=totals.getOrDefault(plan.category,0L)+amount
    }
    due(first,YearMonth.from(day).atEndOfMonth()).forEach { reserve(it.rule) }
    val plans=finance.plans.associateBy { it.id }
    val firstStr=first.toString()
    for(k in finance.waiting.keys)
        if(k !in finance.handled) {
            // 單次 indexOf 掃描取代 substringAfter＋substringBefore 的兩趟走訪。
            val at=k.indexOf('@')
            if(k.substring(at+1)<firstStr) plans[k.substring(0,at)]?.let(::reserve)
        }
    return totals
}

fun Book.outstanding(today:LocalDate):List<Due> {
    val oldest=finance.plans.minOfOrNull { it.startDay } ?: return emptyList()
    val upcoming=finance.plans.mapNotNull { p ->
        p.dates(today.plusDays(1),LocalDate.of(9999,12,31)).map { Due(p,it) }.firstOrNull { it.key !in finance.handled }
    }
    return due(oldest,today)+upcoming.sortedBy { it.date }
}

fun Book.replacePlan(old:Schedule?,draft:Schedule,day:LocalDate):Book {
    draft.validate()
    val handled=finance.handled.toMutableSet()
    val plans=if(old==null) finance.plans+draft else {
        checkInput(old in finance.plans && !old.cancelled,"排程已變更，請重新開啟")
        // 前綴提出迴圈；handled 掃描單遍收集已處理日期。
        val prefix=old.id+"@"
        checkInput(finance.waiting.keys.none { it.startsWith(prefix) },"請先入帳或跳過待處理款項")
        val done=ArrayList<LocalDate>()
        for(k in finance.handled) if(k.startsWith(prefix)) done.add(LocalDate.parse(k.substringAfter('@')))
        checkInput(old.unit!="once" || done.isEmpty(),"此單次排程已處理")
        val floor=periodStart(draft.unit,day,finance.prefs.week)
        val next=periodEnd(draft.unit,floor)
        // A frequency change must not bill a second time in an already settled target period.
        // Carry an advance skip to the new billing date within the same calendar period.
        if(old.unit==draft.unit && draft.unit in listOf("week","month","year")) {
            val active=draft.copy(paused=false,resumeOn=null)
            for(skipped in done) if(skipped>day) {
                val first=periodStart(draft.unit,skipped,finance.prefs.week)
                active.dates(first,periodEnd(draft.unit,first).minusDays(1)).forEach { handled.add(prefix+it) }
            }
        }
        val effective=if(done.any { it>=floor && it<next }) next else day
        checkInput(draft.unit!="once" || LocalDate.parse(draft.start)>=effective,"單次日期已處理，請改選其他日期")
        finance.plans.map { if(it!=old) it else draft.copy(id=old.id,paused=old.paused,resumeOn=effective.toString()) }
    }
    return copy(finance=finance.copy(plans=plans,handled=handled))
}

// 週期起訖共用：下次扣款日、目前期間地板與提前跳過款項的 carryover 都走同一組計算。
private fun periodStart(unit:String,day:LocalDate,week:Int):LocalDate=when(unit) {
    "month" -> day.withDayOfMonth(1)
    "year" -> day.withDayOfYear(1)
    "week" -> day.minusDays(((day.dayOfWeek.value-week+7)%7).toLong())
    else -> day
}

private fun periodEnd(unit:String,start:LocalDate):LocalDate=when(unit) {
    "month" -> start.plusMonths(1)
    "year" -> start.plusYears(1)
    "week" -> start.plusWeeks(1)
    else -> start.plusDays(1)
}

data class Posting(val book:Book,val added:List<Entry>,val pending:List<Due>)

fun Book.settle(day:LocalDate):Posting {
    if(finance.plans.isEmpty()) return Posting(this,emptyList(),emptyList())
    var balance=assets
    val posted=mutableListOf<Entry>()
    val pending=mutableListOf<Due>()
    val waiting=finance.waiting.toMutableMap()
    val handled=finance.handled.toMutableSet()
    val start=finance.plans.minOfOrNull { it.startDay } ?: day
    for(due in due(start,day)) {
        val rule=due.rule
        if(due.key in waiting) continue
        val reason=when {
            rule.amount==null -> "待輸入金額"
            !rule.automatic -> "待確認"
            !rule.income && balance<rule.amount -> "資產不足"
            else -> null
        }
        if(reason!=null) {
            waiting[due.key]=reason
            pending.add(due)
        } else {
            val entry=due.entry(this,requireNotNull(rule.amount))
            balance=Math.addExact(balance,entry.delta)
            posted.add(entry)
            handled.add(due.key)
        }
    }
    if(posted.isEmpty() && pending.isEmpty()) return Posting(this,emptyList(),emptyList())
    // 單遍收集非定期支出日期；以 hashSet 相減避免 removeAll 對 List 的 O(n×m) contains。
    val spendDays=hashSetOf<String>()
    for(p in posted) if(!p.income && !p.recurring) spendDays+=p.date
    val next=copy(entries=if(posted.isEmpty()) entries else entries+posted,finance=finance.copy(waiting=waiting,handled=handled,noSpend=finance.noSpend-spendDays))
    return Posting(next,posted,pending)
}

fun Book.pay(due:Due,amount:Long?,skip:Boolean=false):Book {
    checkInput(due.rule in finance.plans,"排程已變更")
    checkInput(due.key !in finance.handled,"本期已處理")
    val f=finance.copy(handled=finance.handled+due.key,waiting=finance.waiting-due.key)
    if(skip) return copy(finance=f)
    val value=requireNotNull(amount ?: due.rule.amount) { "浮動扣款請輸入實際金額" }
    return copy(entries=entries+due.entry(this,value),finance=if(!due.rule.income && due.rule.unit=="once") f.copy(noSpend=f.noSpend-due.date.toString()) else f).also { it.validate() }
}

fun Book.refund(row:Entry,value:Long,day:LocalDate):Entry {
    // 退款上限單遍累加，不再 filter＋sumOf 兩趟掃描。
    val refunded=entries.sumOf { if(it.refundOf==row.id) it.amount else 0L }
    checkInput(!row.income && value>0 && value<=row.amount-refunded,
        "退款不得超過剩餘支出")
    return Entry(row.item,value,true,row.category,value.toString(),"退款",day.atTime(LocalTime.now()).toString(),
        settings.ledgerId,refundOf=row.id,recurring=row.recurring)
}

val Entry.netExpense get()=if(refundOf!=null) -amount else if(!income) amount else 0L
val Entry.netIncome get()=if(income && refundOf==null) amount else 0L

fun Book.adjust(target:Long,day:LocalDate,note:String):Book {
    checkInput(target in 0..MAX_AMOUNT,"請輸入非負資產")
    val change=Adjustment(day.toString(),target-assets,note)
    return copy(finance=finance.copy(corrections=finance.corrections+change))
}

fun Book.alerts(day:LocalDate):Pair<Book,List<String>> {
    val max=budget(day)
    if(max==null && finance.categoryCaps.isEmpty()) return this to emptyList()
    val month=YearMonth.from(day)
    val messages=linkedMapOf<String,String>()
    val currentWarnings=finance.warned.filterTo(hashSetOf()) { it.startsWith("$month/") }
    fun warn(key:String,label:String,limit:Long,used:Long) {
        for(t in finance.thresholds) {
            val id="$month/$key$t"
            if(id !in currentWarnings && used >= (limit*t+99)/100)
                messages[id]="! "+label+"預算已達 $t% · 餘額 "+(limit-used).money()
        }
    }
    // summary() 與 reserved() 合併為 budgetView() 單遍：spent+reserved 即 summary.expense+reserved。
    val view=budgetView(day)
    if(max!=null) warn("","",max,view.spent+view.reserved)
    if(finance.categoryCaps.isNotEmpty())
        finance.categoryCaps.forEach { (name,cap) -> warn("cat/$name/$cap/",name,cap,view.used[name] ?: 0L) }
    if(messages.isEmpty()) return this to emptyList()
    val updated=copy(finance=finance.copy(warned=currentWarnings+messages.keys))
    return updated to messages.values.toList()
}

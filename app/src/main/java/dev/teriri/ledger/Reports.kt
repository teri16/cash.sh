package dev.teriri.ledger

import java.time.*
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToLong

private val reportDayRange = Regex("""[1-9]\d{0,3}d""")
private val reportYear = Regex("""\d{4}""")
private val reportYearMonth = Regex("""\d{4}[-/]\d{1,2}""")
// 模式與開關表只建一次；report() 不再每次呼叫配置。
private val reportModes=listOf("close","top","cat","trend","compare","asset","summary")
private val reportSwitches=listOf("--daily","--sub","sub","--full","--count","--max","--avg","--amount")

data class Period(val start:LocalDate,val end:LocalDate) {
    init { checkInput(start<=end,"日期區間無效") }
    val days get()=ChronoUnit.DAYS.between(start,end)+1
    private val first=start.toString()
    private val last=end.toString()
    fun includes(row:Entry) = row.date>=first && row.date<=last
}

fun reportPeriod(arg:String,now:LocalDate,week:Int=7):Period {
    fun date(token:String):LocalDate {
        val parts=token.replace('-','/').split('/').map(String::toInt)
        checkInput(parts.size in 2..3,"日期格式錯誤")
        return LocalDate.of(if(parts.size==3) parts[0] else now.year,parts[parts.size-2],parts.last())
    }
    val month=YearMonth.from(now)
    return when {
        arg=="d" || arg=="today" -> Period(now,now)
        arg=="w" -> Period(now.minusDays(((now.dayOfWeek.value-week+7)%7).toLong()),now)
        arg=="m" -> Period(month.atDay(1),now)
        arg=="q" -> Period(now.withDayOfMonth(1).minusMonths((now.monthValue-1)%3L),now)
        arg=="year" -> Period(now.withDayOfYear(1),now)
        reportDayRange.matches(arg) -> Period(now.minusDays(arg.dropLast(1).toLong()-1),now)
        reportYear.matches(arg) -> Year.parse(arg).run { Period(atDay(1),minOf(atMonth(12).atEndOfMonth(),now)) }
        reportYearMonth.matches(arg) -> YearMonth.of(arg.take(4).toInt(),arg.drop(5).toInt()).run {
            Period(atDay(1),minOf(atEndOfMonth(),now))
        }
        '~' in arg -> Period(date(arg.substringBefore('~')),minOf(date(arg.substringAfter('~')),now))
        else -> date(arg).let { Period(it,minOf(it,now)) }
    }
}

private fun percent(n:Long,d:Long)=if(d<=0) "N/A" else String.format(Locale.US,"%.1f%%",n.toDouble()*100/d)
private fun bar(amount:Long,max:Long):String {
    val count=if(max<=0) 0 else (12.0*amount/max).roundToLong().toInt().coerceIn(0,12)
    return "["+"#".repeat(count)+"-".repeat(12-count)+"]"
}

data class Report(val span:Period,val rows:List<Entry>,val lines:List<String>)

fun Book.report(command:String,now:LocalDate,week:Int=finance.prefs.week):Report {
    val args=command.trim().split(SPACES).drop(1)
    val mode=args.firstOrNull { it in reportModes } ?: "summary"
    val period=args.filterNot { it in reportModes || it in reportSwitches || it.startsWith('@') }
    checkInput(period.size<=1 && args.count { it in reportModes }<=1,"例：stat top m --count")
    val scope=period.firstOrNull() ?: if(mode=="close") YearMonth.from(now).minusMonths(1).toString() else "m"
    if(mode=="close") checkInput(args.size==1+period.size && (scope=="m" || reportYearMonth.matches(scope)),"例：stat close 2026-11")
    val span=if(mode=="trend" && period.isEmpty()) Period(now.withDayOfMonth(1).minusMonths(5),now)
        else reportPeriod(scope,now,week)
    val category=args.firstOrNull { it.startsWith('@') }?.drop(1)
    val dailyOnly="--daily" in args
    val scheduledOnly="sub" in args || "--sub" in args
    checkInput(!dailyOnly || !scheduledOnly,"請分開查詢日常與定期收支")
    checkInput(args.count { it.startsWith('@') }<=1 && category?.isBlank()!=true,"請指定一個有效分類")
    val subset=if(!dailyOnly && !scheduledOnly && category==null) entries else entries.filter {
        (!dailyOnly || !it.recurring) && (!scheduledOnly || it.recurring) && (category==null || it.category==category)
    }
    val rows=subset.filter(span::includes)
    // 單遍：收入、支出、定期支出與非零支出清單同時累加。
    var incoming=0L; var spent=0L; var regular=0L
    val costs=ArrayList<Entry>(rows.size)
    for(r in rows) {
        val expense=r.netExpense
        spent+=expense
        incoming+=r.netIncome
        if(expense!=0L) { costs+=r; if(r.recurring) regular+=expense }
    }
    if(mode=="close") return monthlyClose(span,rows,incoming,spent)
    val refunded=costs.mapNotNullTo(hashSetOf()) { it.refundOf }
    val originals=if(refunded.isEmpty()) emptyMap() else entries.filter { it.id in refunded }.associateBy { it.id }
    fun spendingLabel(row:Entry,fallback:String)=(originals[row.refundOf] ?: row).memo.ifBlank { fallback }
    val lines=mutableListOf("${span.start} ~ ${span.end} · TWD")
    fun line(title:String,value:Long) { lines.add(title+"  "+value.money()) }
    line("收入",incoming)
    line("支出",spent)
    line("結餘",incoming-spent)
    lines.add("儲蓄率  "+percent(incoming-spent,incoming))
    when(mode) {
        "compare" -> {
            val across=YearMonth.from(span.start)!=YearMonth.from(span.end)
            val prev=YearMonth.from(span.start).minusMonths(1)
            val other=if(across) {
                checkInput("--full" !in args,"整月比較請選擇單一月份")
                Period(span.start.minusDays(span.days),span.start.minusDays(1))
            } else if("--full" in args) Period(prev.atDay(1),prev.atEndOfMonth())
                else Period(span.start.minusMonths(1),span.end.minusMonths(1))
            val previous=subset.filter(other::includes)
            lines.add("比較基準  ${other.start} ~ ${other.end}")
            // 單遍：前期收入、支出與分類差額同時累加。
            var prior=0L; var priorIncome=0L
            val changes=linkedMapOf<String,Long>()
            for(p in previous) {
                val expense=p.netExpense
                prior+=expense
                priorIncome+=p.netIncome
                changes[p.category]=(changes[p.category] ?: 0L)-expense
            }
            line(if(across) "前期支出" else "上月支出",prior)
            lines.add("支出變化  "+(spent-prior).money()+" · "+percent(spent-prior,prior))
            line("收入變化",incoming-priorIncome)
            rows.forEach { changes[it.category]=(changes[it.category] ?: 0L)+it.netExpense }
            changes.forEach { (cat,delta) -> if(delta!=0L) line(cat,delta) }
        }
        "top" -> {
            val grouped=costs.groupBy { spendingLabel(it,it.category) }.filterValues { list -> list.any { !it.income } }
            val ranking=mapOf<String,(List<Entry>)->Long>(
                "amount" to { it.sumOf(Entry::netExpense) },
                "count" to { list -> list.count { !it.income }.toLong() },
                "max" to { list -> list.maxOfOrNull { it.netExpense.coerceAtLeast(0) } ?: 0 },
                "avg" to { list -> (list.sumOf(Entry::netExpense).toDouble()/list.count { !it.income }.coerceAtLeast(1)).roundToLong() }
            )
            val titles=mapOf("amount" to "消費總額","count" to "消費次數","max" to "單筆最高","avg" to "平均每筆")
            ranking.forEach { (name,metric) ->
                if(args.none { it.removePrefix("--") in ranking } || "--$name" in args) {
                    lines.add("── "+titles[name]+" TOP 5")
                    grouped.mapValues { metric(it.value) }.entries.sortedByDescending { it.value }.take(5)
                        .forEachIndexed { i,p -> line("${i+1}  "+p.key,p.value) }
                }
            }
        }
        "asset" -> {
            // 帳本與校正各掃一遍：依時間排序，單遍即可分出期初與區間內增減。
            val first=span.start.toString()
            val last=span.end.toString()
            var opening=settings.opening
            var periodDelta=0L
            for(row in entries) when {
                row.date<first -> opening+=row.delta
                row.date<=last -> periodDelta+=row.delta
            }
            var changes=0L
            for(c in finance.corrections) when {
                c.date<first -> opening+=c.delta
                c.date<=last -> changes+=c.delta
            }
            if(subset.size!=entries.size) lines.add("資產依全帳本計算")
            line("期初資產",opening)
            line("資產校正",changes)
            val closing=opening+changes+periodDelta
            line("期末資產",closing)
            if(finance.valuations.isNotEmpty()) {
                val holdings=finance.portfolio(span.end.toString())
                lines.add("期初與期末資產為帳本餘額，估值採期末前最後紀錄")
                line("期末投資",holdings.investments)
                line("期末負債",holdings.debts)
                line("期末淨資產",holdings.net(closing))
            }
        }
        "trend" -> {
            val daily=span.days<=31
            val values=linkedMapOf<String,Long>()
            var date=span.start
            checkInput(ChronoUnit.MONTHS.between(YearMonth.from(date),YearMonth.from(span.end))<1200,"請選擇 100 年內的區間")
            // 單遍：趨勢桶累加支出，取代 groupBy＋mapValues 兩趟與每桶清單配置。
            val totals=linkedMapOf<String,Long>()
            val keyLen=if(daily) 10 else 7
            for(r in rows) { val k=r.date.take(keyLen); totals[k]=(totals[k] ?: 0L)+r.netExpense }
            while(date<=span.end) {
                val k=if(daily) date.toString() else YearMonth.from(date).toString()
                values[k]=totals[k] ?: 0L
                date=if(daily) date.plusDays(1) else date.withDayOfMonth(1).plusMonths(1)
            }
            val peak=values.values.maxOrNull() ?: 0L
            values.forEach { (k,v) -> line(k+" "+bar(v,peak),v) }
        }
        else -> {
            line("日常支出",spent-regular)
            line("定期支出",regular)
            line("日均消費",(spent.toDouble()/span.days).roundToLong())
            line("交易筆數",rows.size.toLong())
            lines.add("── "+if(category==null) "支出分類" else "備註明細")
            // 單遍：分類／備註聚合一次累加，取代 groupBy＋mapValues 兩趟。
            val perCategory=linkedMapOf<String,Long>()
            for(c in costs) {
                val name=if(category==null) c.category else spendingLabel(c,"無備註")
                perCategory[name]=(perCategory[name] ?: 0L)+c.netExpense
            }
            perCategory.entries.sortedByDescending { it.value }.forEach { (name,value) ->
                lines.add(name+" "+bar(value,spent)+" "+percent(value,spent)+" "+value.money())
            }
            if(scope=="year" || reportYear.matches(scope)) {
                lines.add("月份   收入 / 支出 / 結餘")
                // 單遍：每月收入與支出同時累加，不再 groupBy 配置每月中間清單。
                val monthly=linkedMapOf<Int,LongArray>()
                for(r in rows) {
                    val acc=monthly.getOrPut(r.date.substring(5,7).toInt()) { LongArray(2) }
                    acc[0]+=r.netIncome
                    acc[1]+=r.netExpense
                }
                for(m in 1..span.end.monthValue) {
                    val acc=monthly[m]
                    val income=acc?.get(0) ?: 0L
                    val out=acc?.get(1) ?: 0L
                    lines.add("$m 月  "+income.money()+"/"+out.money()+"/"+(income-out).money())
                }
            }
        }
    }
    return Report(span,rows,lines)
}

private fun Book.monthlyClose(span:Period,rows:List<Entry>,income:Long,expense:Long):Report {
    val month=YearMonth.from(span.start)
    val prev=month.minusMonths(1)
    val complete=span.end==month.atEndOfMonth()
    val baseline=Period(prev.atDay(1),if(complete) prev.atEndOfMonth() else prev.atDay(minOf(prev.lengthOfMonth(),span.end.dayOfMonth)))
    val totals=mutableMapOf<String,LongArray>()
    var prior=0L
    var scheduled=0L
    fun accumulate(row:Entry,index:Int) {
        val cost=row.netExpense
        if(cost==0L) return
        totals.getOrPut(row.category) { LongArray(2) }[index]+=cost
        if(index==0) prior+=cost else if(row.recurring) scheduled+=cost
    }
    for(row in entries) if(baseline.includes(row)) accumulate(row,0)
    for(row in rows) accumulate(row,1)
    val lines=buildList {
        add((if(complete) "月結" else "月中小計")+" ${span.start} ~ ${span.end} · TWD")
        add("收入  "+income.money())
        add("支出  "+expense.money())
        add("結餘  "+(income-expense).money())
        add("儲蓄率  "+percent(income-expense,income))
        add("日常支出  "+(expense-scheduled).money())
        add("定期支出  "+scheduled.money())
        add("比較基準  ${baseline.start} ~ ${baseline.end}")
        add("支出變化  "+(expense-prior).money())
        add("分類淨支出 · 上期 / 本期 / 增減")
        if(totals.isEmpty()) add("兩期皆無支出")
        for((cat,v) in totals.entries.sortedByDescending { kotlin.math.abs(it.value[1]-it.value[0]) }) {
            val change=v[1]-v[0]
            add(cat+"  "+v[0].money()+" / "+v[1].money()+" / "+(if(change>0) "+" else "")+change.money())
        }
    }
    return Report(span,rows,lines)
}

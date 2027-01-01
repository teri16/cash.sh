package dev.teriri.ledger

import android.app.DatePickerDialog
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.LocalDate

@Composable
fun RecurringOverview(vm:CashModel,b:Book) {
    val lines=remember(b,vm.day) {
        val month=vm.day.toString().take(7)
        val open=b.outstanding(vm.day).filter { !it.rule.income && it.rule.unit!="once" }
        val upcoming=open.groupBy { it.rule.id }.values.map { list ->
            val d=list.first()
            val status=if(d.date<=vm.day) "待處理" else "預定"
            val due=list.count { it.date<=vm.day }
            status+" "+d.date.toString().takeLast(5)+" "+d.rule.text()+
                (if(due>1) " 等${due}期" else "")
        }
        val paid=b.entries.filter { it.recurring && !it.income && it.date.startsWith(month) }
            .sortedByDescending { it.date }.map { "已扣 "+it.date.takeLast(5)+" "+it.memo.ifBlank { it.category }+" −"+it.amount.money() }
        // 行尾空白摺入 remember 區塊，重組不再逐行重新串接。
        (upcoming.filter { it.startsWith("待") }+paid+upcoming.filterNot { it.startsWith("待") })
            .map { it+"   " }
    }
    Row(Modifier.fillMaxWidth().clickable { vm.submit("sub") }.padding(vertical=5.dp)) {
        Label(remember(lines) { "定期扣款 "+(if(lines.size>1) "› " else " ") },blue,14)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            if(lines.isEmpty()) Label("尚無扣款 · sub",muted,14)
            lines.forEach { Label(it,if(it.startsWith("待")) amber else ink,14) }
        }
    }
}

private val cycles=linkedMapOf("month" to "每月","week" to "每週","year" to "每年","day" to "每日","once" to "單次")
// 週期選項與反查表只建一次：不再每次重複製清單，點擊反查也降為 O(1)。
private val cycleValues=cycles.values.toList()
private val cycleKeys=cycles.entries.associate { it.value to it.key }
private val panelFilters=listOf("全部","待處理","執行中","暫停","已結束")
// 統計模式表與兩組 Chips 按鍵只建一次，不再每次重組配置。
private val statModes=linkedMapOf("分類" to "cat","同期比較" to "compare","排行" to "top","資產" to "asset","趨勢" to "trend","月結" to "close")
private val statFirstKeys=statModes.keys.take(3)
private val statRestKeys=statModes.keys.drop(3)
private val statDateChips=listOf("開始日","結束日","重設")
// 進階設定按鈕兩態標籤只建一次；表單按鍵不再串接。
private val advancedOnLabel="收合進階設定"
private val advancedOffLabel="進階設定 · 週期、結束日與提醒"
// 排程列快照：欄位按鍵重組時直接重用，不再逐列 text()／frequency() 串接或 buildList。
private data class PlanRow(val title:String,val sub:String,val status:String,val actions:List<String>,val pending:Boolean)

fun Schedule.frequency()=if(step==1) cycles.getValue(unit) else "每 "+step+" "+cycles.getValue(unit).removePrefix("每")

@Composable
fun SchedulePanel(vm:CashModel,b:Book) {
    var editing by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Schedule?>(null) }
    val open=remember(b,vm.day) { b.outstanding(vm.day).groupBy { it.rule.id } }
    if(editing) {
        PlanForm(vm,b,selected) { editing=false; vm.error="" }
        return
    }
    val totals=remember(b,vm.day) {
        val month=vm.day.toString().take(7)
        // 單遍：本月已扣金額一次累加。
        var paid=0L
        for(e in b.entries) if(e.recurring && e.date.startsWith(month)) paid+=e.netExpense
        val pending=b.due(vm.day.withDayOfMonth(1),vm.day.withDayOfMonth(vm.day.lengthOfMonth()))
            .filter { !it.rule.income && it.rule.unit!="once" }
        // 單遍：待定金額與浮動筆數同時累加。
        var fixed=0L
        var unknown=0
        for(d in pending) { val a=d.rule.amount; if(a==null) unknown++ else fixed+=a }
        val reserved=b.reserved(vm.day)
        "本月已扣 "+paid.money()+" · 待扣 "+fixed.money()+
            (if(unknown>0) " · 浮動 $unknown 筆" else "")+
            (if(reserved>fixed) "\n前期未結清 "+(reserved-fixed).money() else "")
    }
    Label(totals,mint,14)
    Button(onClick={ selected=null; editing=true }) { Text("Add") }
    Label("新增定期扣款 · 預設每月自動入帳",muted,13)
    if(b.finance.plans.none { !it.cancelled }) Label("尚未設定排程")
    var filter by remember { mutableStateOf("全部") }
    // 篩選列字串只在篩選變動時重串接；列內 Field 按鍵不再重新配置清單。
    val filterLabels=remember(filter) { panelFilters.map { if(it==filter) "● $it" else it } }
    // 篩選與排序只在排程、待處理清單、篩選或日期變動時重算；
    // 列內 Field 輸入引發的重組不再重新過濾＋排序全部排程。
    val plans=remember(b.finance.plans,open,filter,vm.day) {
        b.finance.plans.withIndex().filter { (_,p) ->
            val d=open[p.id]?.firstOrNull()
            !p.cancelled && when(filter) {
                "待處理" -> d!=null && d.date<=vm.day
                "暫停" -> p.paused
                "已結束" -> !p.paused && d==null
                "執行中" -> !p.paused && d!=null
                else -> true
            }
        }.sortedBy { open[it.value.id]?.firstOrNull()?.date ?: LocalDate.MAX }
    }
    if(plans.isEmpty() && filter!="全部") Label("沒有符合的排程",muted)
    // 列字串與動作按鈕只在排程、待處理、日期或等待狀態變動時重建；
    // 列內 Field 按鍵重組不再逐列 text()／frequency() 串接或 buildList。
    val planRows=remember(plans,open,vm.day,b.finance.waiting) {
        plans.map { (i,p) ->
            val d=open[p.id]?.firstOrNull()
            val pending=d!=null && d.date<=vm.day
            val status=when {
                pending -> b.finance.waiting[d?.key] ?: "待處理"
                p.paused -> "暫停中"
                d==null -> "已結束"
                else -> "下次"
            }
            val actions=buildList {
                if(pending) add("Pay")
                if(d!=null) add("Skip")
                if(!pending && (d!=null || p.paused)) add("Edit")
                if((d!=null || p.paused) && !(pending && p.unit=="once")) add(if(p.paused) "Resume" else "Pause")
                if(!pending) add("Remove")
            }
            PlanRow("#${i+1}  "+p.text(),
                p.category+" · "+p.frequency()+(if(p.automatic && p.amount!=null) " · 自動" else " · 手動"),
                status+" "+(d?.date?.toString() ?: p.start)+(if(p.paused && pending) " · 已暫停" else ""),
                actions,pending)
        }
    }
    plans.forEachIndexed { idx,(i,p) ->
        val r=planRows[idx]
        val d=open[p.id]?.firstOrNull()
        Rule()
        Label(r.title,if(p.income) mint else ink,17)
        Label(r.sub,muted,13)
        Label(r.status,if(r.pending) amber else blue)
        var actual by remember(p,d) { mutableStateOf("") }
        if(r.pending && p.amount==null) Field("實際價格",actual) { actual=it }
        Chips(r.actions) { action ->
            if(action=="Edit") { selected=p; editing=true; vm.error="" }
            else vm.submit("sub "+(if(action=="Remove") "rm" else action.lowercase())+" "+(i+1)+
                (if(action=="Pay") " "+actual.trim() else ""))
        }
    }
}

@Composable
private fun PlanForm(vm:CashModel,b:Book,p:Schedule?,back:()->Unit) {
    val host=LocalHost.current
    var date by remember { mutableStateOf(p?.start?.let { LocalDate.parse(it) } ?: vm.day) }
    var price by remember { mutableStateOf(p?.amount?.toString() ?: if(p==null) "" else "?") }
    var category by remember { mutableStateOf(p?.category.orEmpty()) }
    var memo by remember { mutableStateOf(p?.memo.orEmpty()) }
    var unit by remember { mutableStateOf(p?.unit ?: "month") }
    var advanced by remember { mutableStateOf(false) }
    var interval by remember { mutableStateOf((p?.step ?: 1).toString()) }
    var lead by remember { mutableStateOf((p?.lead ?: 1).toString()) }
    var end by remember { mutableStateOf(p?.end?.let { LocalDate.parse(it) }) }
    var auto by remember { mutableStateOf(p?.automatic ?: true) }
    var income by remember { mutableStateOf(p?.income ?: false) }
    Label(if(p==null) "新增排程" else "編輯排程 · 保留歷史交易",mint)
    OutlinedButton(onClick={
        DatePickerDialog(host,{ _,y,m,d -> date=LocalDate.of(y,m+1,d) },date.year,date.monthValue-1,date.dayOfMonth).show()
    }) { Text("日期  $date") }
    Field("價格（可用算式，浮動填 ?）",price) { price=it }
    Field("分類",category) { category=it }
    Chips(remember(b,income) { b.frequentCategories(income) }) { category=it }
    Field("備註（選填）",memo) { memo=it }
    Chips(remember(b,income,category) { b.frequentNotes(income,category) }) { memo=it }
    // 摘要字串與模式按鈕只在相關狀態變動時重建；
    // 價格、分類或備註欄按鍵不再重新串接或配置清單。
    val summary=remember(auto,price,unit,interval,income) {
        (if(income) "收入" else "支出")+" · "+cycles[unit]+
            (if(unit!="once" && interval!="1") " × "+interval else "")+
            (if(auto && price.trim()!="?") " · 自動入帳" else " · 手動確認")
    }
    Label(summary,blue)
    Chips(cycleValues) { v -> unit=cycleKeys.getValue(v) }
    Chips(remember(auto,income) { listOf(if(auto) "Manual" else "Auto",if(income) "Expense" else "Income") }) {
        when(it) { "Auto" -> auto=true; "Manual" -> auto=false; else -> { income=!income; category="" } }
    }
    TextButton(onClick={advanced=!advanced}) { Text(if(advanced) advancedOnLabel else advancedOffLabel) }
    if(advanced) {
        if(unit!="once") {
            Field("間隔（1–365 個週期）",interval,true) { interval=it.take(3) }
            TextButton(onClick={
                val current=end ?: maxOf(vm.day,date)
                DatePickerDialog(host,{ _,y,m,d -> end=LocalDate.of(y,m+1,d) },
                    current.year,current.monthValue-1,current.dayOfMonth).show()
            }) { Text(remember(end) { "結束日  "+(end?.toString() ?: "不限") }) }
            if(end!=null) TextButton(onClick={ end=null }) { Text("清除結束日") }
        }
        Field("提前提醒天數（0–365）",lead,true) { lead=it.take(3) }
    }
    if(date==vm.day && auto && price.trim()!="?") Label("今天到期的款項確認後會嘗試立即入帳",amber,13)
    Row {
        Button(onClick={
            runCatching {
                val cat=category.trim()
                checkInput(cat.isNotEmpty() && cat.length<=32,"請輸入 1 至 32 字的分類")
                checkInput(date>=vm.day || p?.start==date.toString(),"請選擇今天或之後的日期")
                val amount=if(price.trim()=="?") null else Calculator(price.trim()).amount()
                val base=p ?: Schedule(cat,amount,income,cat,date.toString(),unit)
                val step=if(unit=="once") 1 else interval.toIntOrNull() ?: 0
                val advance=lead.toIntOrNull() ?: -1
                checkInput(step in 1..365 && advance in 0..365,"請檢查進階設定的週期與提醒天數")
                checkInput(unit=="once" || end==null || end!!>=maxOf(date,vm.day),"結束日須在開始日及今天以後，或選同一天")
                vm.error=""
                vm.plan(base.copy(item=cat,category=cat,note=memo.trim(),amount=amount,income=income,
                    start=date.toString(),unit=unit,automatic=auto,step=step,lead=advance,end=if(unit=="once") null else end?.toString(),
                    anchor=if(base.start==date.toString() && unit==base.unit) base.anchor else 0),p)
            }.onFailure { vm.error=it.message ?: "請確認排程資料" }
        },enabled=!vm.busy) { Text("Save") }
        TextButton(onClick=back) { Text("Back") }
    }
}

@Composable
fun StatPanel(vm:CashModel,b:Book) {
    var view by remember { mutableStateOf("分類") }
    val host=LocalHost.current
    var from by remember(vm.day) { mutableStateOf<LocalDate?>(null) }
    var through by remember(vm.day) { mutableStateOf(vm.day) }
    val start=from ?: if(view=="趨勢") vm.day.withDayOfMonth(1).minusMonths(5) else vm.day.withDayOfMonth(1)
    fun choose(first:Boolean) {
        val date=if(first) start else through
        DatePickerDialog(host,{ _,y,m,d ->
            val selected=LocalDate.of(y,m+1,d)
            if(selected>vm.day || (first && selected>through) || (!first && selected<start) ||
                java.time.temporal.ChronoUnit.MONTHS.between((if(first) selected else start).withDayOfMonth(1),
                    (if(first) through else selected).withDayOfMonth(1))>=1200) vm.error="日期須依序排列、不超過今天，最多 100 年"
            else {
                from=if(first) selected else start
                if(!first) through=selected
                vm.error=""
            }
        },date.year,date.monthValue-1,date.dayOfMonth).show()
    }
    val cmd=if(view=="月結") "stat close" else "stat "+statModes.getValue(view)+(if(from==null) "" else " $start~$through")
    LaunchedEffect(cmd) { vm.reportCommand=cmd }
    Label(if(view=="月結") "上月 · 月結" else if(from!=null) "自訂 · "+view else if(view=="趨勢") "近半年 · 趨勢" else "本月 · "+view,mint,17)
    Chips(statFirstKeys) { view=it }
    Chips(statRestKeys) { view=it }
    Rule()
    if(view!="月結") Chips(statDateChips) { when(it) { "重設" -> { from=null; through=vm.day; vm.error="" }; else -> choose(it=="開始日") } }
    val lines=remember(b,cmd,vm.day) { b.report(cmd,vm.day).lines }
    // 比較前綴與內文清單只在報表行或檢視變動時重切，重組不再重複 slice＋drop＋map。
    val parts=remember(lines,view) {
        (if(view=="同期比較") lines.slice(1..2).map { "本期"+it } else emptyList()) to
            lines.drop(if(view=="月結") 1 else 5)
    }
    Label(lines.first(),muted,13)
    parts.first.forEach { Label(it) }
    parts.second.forEach { Label(it) }
    if(view=="分類" && lines.last().startsWith("──")) Label("此區間尚無支出",muted)
}

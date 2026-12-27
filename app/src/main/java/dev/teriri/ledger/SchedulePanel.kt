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
            status+" "+d.date.toString().takeLast(5)+" "+d.rule.text()+
                (if(list.count { it.date<=vm.day }>1) " 等${list.count { it.date<=vm.day }}期" else "")
        }
        val paid=b.entries.filter { it.recurring && !it.income && it.date.startsWith(month) }
            .sortedByDescending { it.date }.map { "已扣 "+it.date.takeLast(5)+" "+it.memo.ifBlank { it.category }+" −"+it.amount.money() }
        upcoming.filter { it.startsWith("待") }+paid+upcoming.filterNot { it.startsWith("待") }
    }
    Row(Modifier.fillMaxWidth().clickable { vm.submit("sub") }.padding(vertical=5.dp)) {
        Label("定期扣款 "+(if(lines.size>1) "› " else " "),blue,14)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            if(lines.isEmpty()) Label("尚無扣款 · sub",muted,14)
            lines.forEach { Label(it+"   ",if(it.startsWith("待")) amber else ink,14) }
        }
    }
}

private val cycles=linkedMapOf("month" to "每月","week" to "每週","year" to "每年","day" to "每日","once" to "單次")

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
    Button(onClick={ selected=null; editing=true }) { Text("Add") }
    Label("新增定期扣款 · 預設每月自動入帳",muted,13)
    if(b.finance.plans.none { !it.cancelled }) Label("尚未設定排程")
    b.finance.plans.forEachIndexed { i,p ->
        if(p.cancelled) return@forEachIndexed
        val d=open[p.id]?.firstOrNull()
        val pending=d!=null && d.date<=vm.day
        val status=when {
            pending -> b.finance.waiting[d?.key] ?: "待處理"
            p.paused -> "暫停中"
            d==null -> "已結束"
            else -> "下次"
        }
        Rule()
        Label("#${i+1}  "+p.text(),if(p.income) mint else ink,17)
        Label(p.category+" · "+p.frequency()+
            (if(p.automatic && p.amount!=null) " · 自動" else " · 手動"),muted,13)
        Label(status+" "+(d?.date?.toString() ?: p.start)+(if(p.paused && pending) " · 已暫停" else ""),if(pending) amber else blue)
        var actual by remember(p,d) { mutableStateOf("") }
        if(pending && p.amount==null) Field("實際價格",actual) { actual=it }
        val actions=buildList {
            if(pending) add("Pay")
            if(d!=null) add("Skip")
            if(!pending && (d!=null || p.paused)) add("Edit")
            if((d!=null || p.paused) && !(pending && p.unit=="once")) add(if(p.paused) "Resume" else "Pause")
            if(!pending) add("Remove")
        }
        Chips(actions) { action ->
            if(action=="Edit") { selected=p; editing=true; vm.error="" }
            else vm.submit("sub "+(if(action=="Remove") "rm" else action.lowercase())+" "+(i+1)+
                (if(action=="Pay") " "+actual.replace(" ","") else ""))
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
    Label((if(income) "收入" else "支出")+" · "+cycles[unit]+
        (if(p!=null && unit==p.unit && p.step>1) " × "+p.step else "")+
        (if(auto && price.trim()!="?") " · 自動入帳" else " · 手動確認"),blue)
    Chips(cycles.values.toList()) { v -> unit=cycles.entries.first { it.value==v }.key }
    Chips(listOf(if(auto) "Manual" else "Auto",if(income) "Expense" else "Income")) {
        when(it) { "Auto" -> auto=true; "Manual" -> auto=false; else -> { income=!income; category="" } }
    }
    if(p?.end!=null) Label("結束日 "+p.end,muted,13)
    if(date==vm.day && auto && price.trim()!="?") Label("今天到期的款項確認後會嘗試立即入帳",amber,13)
    Row {
        Button(onClick={
            runCatching {
                val cat=category.trim()
                checkInput(cat.isNotEmpty() && cat.length<=32,"請輸入 1 至 32 字的分類")
                checkInput(date>=vm.day || p?.start==date.toString(),"請選擇今天或之後的日期")
                val amount=if(price.trim()=="?") null else Calculator(price.trim()).amount()
                val base=p ?: Schedule(cat,amount,income,cat,date.toString(),unit)
                vm.error=""
                vm.plan(base.copy(item=cat,category=cat,note=memo.trim(),amount=amount,income=income,
                    start=date.toString(),unit=unit,automatic=auto,step=if(unit==base.unit) base.step else 1,
                    anchor=if(base.start==date.toString() && unit==base.unit) base.anchor else 0),p)
            }.onFailure { vm.error=it.message ?: "請確認排程資料" }
        },enabled=!vm.busy) { Text("Save") }
        TextButton(onClick=back) { Text("Back") }
    }
}

@Composable
fun StatPanel(vm:CashModel,b:Book) {
    val modes=linkedMapOf("分類" to "cat","同期比較" to "compare","排行" to "top","資產" to "asset","趨勢" to "trend")
    var view by remember { mutableStateOf("分類") }
    val cmd="stat "+modes.getValue(view)
    LaunchedEffect(cmd) { vm.reportCommand=cmd }
    Label(if(view=="趨勢") "近半年 · 趨勢" else "本月 · "+view,mint,17)
    Chips(modes.keys.take(3)) { view=it }
    Chips(modes.keys.drop(3)) { view=it }
    Rule()
    val lines=remember(b,cmd,vm.day) { b.report(cmd,vm.day).lines }
    Label(lines.first(),muted,13)
    if(view=="同期比較") lines.slice(1..2).forEach { Label("本月"+it) }
    lines.drop(5).forEach { Label(it) }
    if(view=="分類" && lines.last().startsWith("──")) Label("本月尚無支出",muted)
}

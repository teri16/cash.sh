package dev.teriri.ledger

import androidx.compose.runtime.*
import androidx.compose.material3.*
import java.time.LocalDate
import java.math.BigDecimal
import java.math.RoundingMode

internal fun savingsRate(income:Long,expense:Long):String =
    if(income<=0) "無收入" else BigDecimal.valueOf(income-expense).movePointRight(2)
        .divide(BigDecimal.valueOf(income),1,RoundingMode.HALF_UP).toPlainString()+"%"

internal data class BudgetView(val remaining:Long?,val funds:Long,val daily:Long,
    val reserved:Long,val spent:Long,val forecast:Long,val saved:Long,val rate:String,val used:Map<String,Long>,val reservedByCategory:Map<String,Long>)

internal fun Book.budgetView(day:LocalDate):BudgetView {
    val month=day.toString().take(7)
    val used=mutableMapOf<String,Long>()
    var income=0L
    var spent=0L
    var ordinary=0L
    for(row in entries) {
        if(!row.date.startsWith(month)) continue
        income+=row.netIncome
        spent+=row.netExpense
        if(!row.recurring) ordinary+=row.netExpense
        if(row.netExpense!=0L) used[row.category]=used.getOrDefault(row.category,0L)+row.netExpense
    }
    val reserve=reservedByCategory(day)
    reserve.forEach { (name,amount) -> used[name]=used.getOrDefault(name,0L)+amount }
    val pending=reserve.values.sum()
    val remaining=budget(day)?.minus(spent)?.minus(pending)
    val funds=(assets-pending).coerceAtLeast(0)
    val days=day.lengthOfMonth()-day.dayOfMonth
    val daily=minOf(funds,remaining ?: funds).coerceAtLeast(0)/(days+1)
    val future=BigDecimal.valueOf(ordinary.coerceAtLeast(0)).multiply(BigDecimal.valueOf(days.toLong()))
        .divide(BigDecimal.valueOf(day.dayOfMonth.toLong()),0,RoundingMode.CEILING).longValueExact()
    return BudgetView(remaining,funds,daily,pending,spent,spent+pending+future,income-spent,savingsRate(income,spent),used,reserve)
}

internal fun Finance.withCap(category:String,amount:Long):Finance {
    checkInput(category.isNotBlank() && category.length<=32 && category==category.trim() &&
        category.none { it.isISOControl() } && amount in 0..MAX_AMOUNT,"請輸入有效分類和 0 至 12 位金額")
    val caps=if(amount==0L) categoryCaps-category else categoryCaps+(category to amount)
    checkInput(caps.size<=100,"最多設定 100 個分類預算")
    return copy(categoryCaps=caps)
}

internal fun CashModel.setCap(category:String,value:Long) {
    change("✓ "+category+if(value==0L) " 已停用分類預算" else " 每月預算 "+value.money()) {
        checkInput(category in it.categories(false) || category in it.finance.categoryCaps,"找不到支出分類")
        it.copy(finance=it.finance.withCap(category,value))
    }
}

internal fun CashModel.setGoal(value:Long) {
    change(if(value==0L) "✓ 已停用儲蓄目標" else "✓ 每月儲蓄目標 "+value.money()) {
        checkInput(value in 0..MAX_AMOUNT,"儲蓄目標限 0 至 12 位整數")
        it.copy(finance=it.finance.copy(savingGoal=value))
    }
}

@Composable
internal fun BudgetPlan(vm:CashModel,book:Book) {
    val state=remember(book,vm.day) { book.budgetView(vm.day) }
    val f=book.finance
    // budget() 每次重組都掃描預算表鍵；同一 (book,day) 只解析一次。
    val limit=remember(book,vm.day) { book.budget(vm.day) }
    val goal=f.savingGoal
    // 摘要字串只在預算狀態、上限或目標變動時重建；目標與上限欄按鍵不再重新格式化。
    val head=remember(state,limit,goal) {
        listOf<String?>("每日可用 "+state.daily.money()+" 元 · 含今天",
            "預留扣款 "+state.reserved.money()+" · 可用資金 "+state.funds.money(),
            "預算餘額 "+(state.remaining?.money() ?: "未設定")+" · 預估月底支出 "+state.forecast.money(),
            if(limit!=null && state.forecast>limit) "預估超支 "+(state.forecast-limit).money() else null,
            "本月儲蓄 "+state.saved.money()+" · 儲蓄率 "+state.rate,
            if(goal>0) (if(state.saved>=goal) "已達每月目標 "+goal.money() else "距目標尚差 "+(goal-state.saved).money()) else null)
    }
    Label(head[0]!!,mint)
    Label(head[1]!!,muted,13)
    Label(head[2]!!)
    head[3]?.let { Label(it,coral) }
    Label("依本月日常淨支出均速推估，含固定扣款預留，未計未定金額。",muted,13)
    Label(head[4]!!,blue)
    head[5]?.let { Label(it) }
    var target by remember(goal) { mutableStateOf(goal.takeIf { it>0 }?.toString().orEmpty()) }
    Field("每月儲蓄目標（0 停用）",target,true) { target=it }
    Button(enabled=!vm.busy && target.toLongOrNull() in 0L..MAX_AMOUNT,onClick={vm.setGoal(target.toLong())}) { Text("Save goal") }
    Rule()
    Label("分類預算 · 每月沿用",blue)
    Label("包含預留扣款，獨立提醒，不會增加總預算。點選分類可修改。",muted,13)
    val options=remember(book) { book.frequentCategories(false) }
    var category by remember { mutableStateOf("") }
    var cap by remember { mutableStateOf("") }
    fun choose(name:String) { category=name; cap=f.categoryCaps[name]?.toString().orEmpty() }
    Chips(options) { choose(it) }
    Field("支出分類",category) { category=it }
    Field("每月上限（0 停用）",cap,true) { cap=it }
    Button(enabled=!vm.busy && category.isNotBlank() && cap.toLongOrNull() in 0L..MAX_AMOUNT,
        onClick={vm.setCap(category.trim(),cap.toLong())}) { Text("Save limit") }
    // 排序清單與列字串只在分類上限或用量變動時重建；欄位按鍵不再重排或重新串接。
    val caps=remember(f.categoryCaps,state) {
        f.categoryCaps.entries.sortedBy { (name,max) -> max-(state.used[name] ?: 0L) }.map { (name,max) ->
            val amount=state.used[name] ?: 0L
            val pending=state.reservedByCategory[name] ?: 0L
            val status=if(amount>max) "超支 "+(amount-max).money() else "可用 "+(max-amount).money()
            Triple(name,amount>max,name+"  "+status+" / 上限 "+max.money()+"\n淨支出 "+(amount-pending).money()+" · 預留 "+pending.money())
        }
    }
    caps.forEach { (name,over,text) ->
        TextButton(onClick={choose(name)}) { Text(text,color=if(over) coral else mint) }
    }
}

package dev.teriri.ledger

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun categoryColor(name:String?)=when(name) {
    "綠" -> mint
    "藍" -> blue
    "紅" -> coral
    "黃" -> amber
    else -> ink
}

// 模式與色板選項只建一次；面板重組不再配置。
private val modeChips=listOf("支出","收入","分類","備註")
private val tintLabels=listOf("預設","綠","藍","紅","黃")

@Composable
fun FavoritePanel(vm:CashModel,b:Book) {
    var draft by remember { mutableStateOf(b.finance.prefs) }
    var income by remember { mutableStateOf(false) }
    var notes by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var limit by remember(search,income,notes) { mutableIntStateOf(12) }
    val prefix=if(income) "+" else "-"
    val names=remember(b,income,notes) {
        if(notes) b.entries.asReversed().asSequence().filter { it.income==income && it.refundOf==null }
            .map { it.memo }.filter { it.isNotBlank() }.groupingBy { it }.eachCount()
            .entries.sortedByDescending { it.value }.map { it.key }
        else b.frequentCategories(income)
    }
    val order=if(notes) draft.pinnedNotes else draft.categoryOrder
    val shown=remember(order,names,search,prefix) {
        val rank=order.withIndex().associate { it.value to it.index }
        names.filter { it.contains(search,true) }.sortedBy { rank[prefix+it] ?: Int.MAX_VALUE }
    }
    Label((if(income) "收入" else "支出")+" · "+(if(notes) "備註" else "分類"),mint)
    Chips(modeChips) {
        when(it) { "支出","收入" -> income=it=="收入"; else -> notes=it=="備註" }
        search=""
    }
    Field("搜尋",search) { search=it }
    Label("點 ↑ 移至最前。隱藏只影響快速填寫，保留原始帳目。",muted,13)
    Button(enabled=!vm.busy,onClick={vm.preferences(draft)}) { Text("Save") }
    if(shown.isEmpty()) Label("沒有符合的項目",muted)
    shown.take(limit).forEach { name ->
        val key=prefix+name
        val hidden=notes && key in draft.hiddenNotes
        Rule()
        Label((if(key in order) "★ " else "")+name,if(notes) ink else categoryColor(draft.categoryTint[key]))
        Chips(buildList {
            if(!hidden) add("↑")
            if(key in order) add("取消釘選")
            if(notes) add(if(hidden) "顯示" else "隱藏")
        }) { action ->
            val next=if(action=="↑") listOf(key)+(order-key) else order-key
            draft=if(!notes) draft.copy(categoryOrder=next)
                else draft.copy(pinnedNotes=next,hiddenNotes=when(action) {
                    "隱藏" -> draft.hiddenNotes+key
                    "顯示" -> draft.hiddenNotes-key
                    else -> draft.hiddenNotes
                })
        }
        if(!notes) Row {
            tintLabels.forEach { tint ->
                Label(tint,categoryColor(tint),14,Modifier.clickable {
                    draft=draft.copy(categoryTint=if(tint=="預設") draft.categoryTint-key else draft.categoryTint+(key to tint))
                }.padding(7.dp))
            }
        }
    }
    if(shown.size>limit) TextButton(onClick={limit+=12}) { Text("More") }
    if(shown.size>3) Button(enabled=!vm.busy,onClick={vm.preferences(draft)}) { Text("Save") }
}

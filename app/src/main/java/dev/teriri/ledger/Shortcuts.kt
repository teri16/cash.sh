package dev.teriri.ledger

import androidx.compose.foundation.*
import kotlinx.coroutines.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

val defaultKeys=listOf("home","set","clear","ls","month","stat","sub","budget","history","help","config")
val availableKeys=defaultKeys+listOf("week","year","asset","cat","alias","version","android","privacy","zero")
val legacyBackupKeys=setOf("backup","restore","drive")
val hiddenKeys=legacyBackupKeys+setOf("export","redo","undo")
fun activeKeys(keys:List<String>)=keys.filter { it in availableKeys }.distinct().ifEmpty { defaultKeys }

@Composable
private fun Key(name:String,enabled:Boolean,action:()->Unit) {
    Label(name,blue,16,Modifier.clickable(enabled=enabled,onClick=action)
        .padding(horizontal=12.dp,vertical=13.dp))
}

@Composable
fun Toolbar(vm:CashModel, book:Book) {
    val prefix=vm.input.trimStart()
    val assist=remember(book,prefix,vm.day,vm.history) { assist(prefix,book,vm.day,vm.history) }
    val day=vm.day
    val extra=key(prefix,book,day) {
        produceState(emptyList<Completion>()) {
            if('@' in prefix || "//" in prefix) {
                delay(100)
                value=withContext(Dispatchers.Default) { fillOptions(prefix,book,day) }
            }
        }.value
    }
    val suggestions=extra.ifEmpty { assist.choices }
    fun replace(text:String) { vm.input=text.take(1200); vm.error="" }
    fun append(text:String) { replace(vm.input+text) }
    if(suggestions.isNotEmpty() || assist.hint.isNotBlank()) {
        key(prefix) {
            Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                suggestions.forEach { s -> Key(s.label,!vm.busy) { replace(s.value) } }
                if(assist.hint.isNotBlank()) Label(assist.hint,if(assist.warning) amber else muted,13)
            }
        }
    }
    Row {
        Key("↑",!vm.busy) { vm.navigate(1) }
        Key("↓",!vm.busy) { vm.navigate(-1) }
        key(prefix.isBlank()) {
            Column(Modifier.weight(1f)) {
                if(prefix.isBlank()) {
                    val n=book.finance.prefs.rows
                    vm.shortcuts.chunked((vm.shortcuts.size+n-1)/n).forEach { group ->
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                        group.forEach { name ->
                        Key(name,!vm.busy) {
                            vm.submit(when(name) {
                                "month" -> "ls m"
                                "week" -> "ls w"
                                "year" -> "ls year"
                                else -> name
                            })
                        }
                    }
                    }
                    }
                } else Row(Modifier.horizontalScroll(rememberScrollState())) {
                    val keys=if(prefix.any { it.isDigit() } || prefix.startsWith('='))
                        listOf("+","-","×","÷","(",")","@","//",";") else listOf("Tab","+","-","@","/","~","=",";")
                    keys.forEach { key ->
                        Key(key,!vm.busy) {
                            if(key=="Tab") replace((suggestions.firstOrNull()?.value ?: vm.input).trimEnd()+" ")
                            else append(key)
                        }
                    }
                    Key("Clear",!vm.busy) { replace("") }
                }
            }
        }
    }
}

@Composable
fun CommandPanel(vm:CashModel) {
    when(vm.panel) {
        "指令歷史" -> {
            Field("搜尋指令",vm.input) { vm.input=it }
            val hits=remember(vm.history,vm.input) { historyMatches(vm.history,vm.input) }
            hits.forEach { (i,cmd) ->
                Label("${i+1}  $cmd",blue,14,
                    Modifier.fillMaxWidth().clickable { vm.input=""; vm.panel=""; vm.settingsOpen=false; vm.replay(cmd) }.padding(8.dp))
            }
            if(hits.isEmpty()) Label(if(vm.history.isEmpty()) "尚無指令紀錄" else "找不到相符指令",muted)
        }
        "快捷列" -> {
            var value by remember { mutableStateOf(vm.shortcuts.joinToString(" ")) }
            Label("用空格分隔，順序由左至右。可用按鍵如下",muted,14)
            Label(availableKeys.joinToString("  "),blue,14)
            Field("快捷鍵",value) { value=it }
            val keys=value.split(' ').filter { it.isNotBlank() }.distinct()
            Button(enabled=keys.isNotEmpty() && keys.all { it in availableKeys } && !vm.busy,
                onClick={ vm.toolbar(keys) }) { Text("Save") }
            TextButton(onClick={value=defaultKeys.joinToString(" ")}) { Text("Reset") }
        }
        "確認刪除多筆" -> {
            Label("刪除 ${vm.toDelete.size} 筆，淨額 ${vm.toDelete.sumOf { it.delta }.money()} 元？",coral)
            vm.toDelete.forEach { Label(it.date+" "+it.line(),size=13) }
            Button(enabled=!vm.busy,onClick=vm::confirmDelete) { Text("Delete") }
        }
        "批次記帳" -> {
            val rows=remember(vm.batchLines,vm.book,vm.day) { vm.batchLines.map { runCatching { vm.parseBatch(it) } } }
            val warnings=remember(rows,vm.book) { duplicateSources(vm.book!!.entries,rows.map { it.getOrNull() }) }
            var reviewed by remember(rows,vm.book) { mutableStateOf(false) }
            vm.batchLines.forEachIndexed { i,line ->
                Field("第 ${i+1} 筆",line) { value -> vm.batchLines=vm.batchLines.toMutableList().apply { set(i,value) } }
                val row=rows[i].getOrNull()
                if(row!=null) {
                    Label(row.date+"  "+row.line(),mint,13)
                    warnings[i]?.let { Label("可能重複記帳 · "+it,amber,13) }
                    if(!row.income && row.amount>vm.book!!.settings.limit) Label("超過單筆支出門檻",coral)
                } else {
                    Label(rows[i].exceptionOrNull()?.message ?: "請檢查輸入",coral,13)
                    val book=vm.book!!
                    val parsed=runCatching { datedEntry(expand(line.trim(),book.aliases),book,vm.day) }.getOrNull()
                    if(parsed!=null) Chips(book.frequentCategories(parsed.income)) { category ->
                        val suffix=if("//" in line) " //"+line.substringAfter("//") else ""
                        vm.batchLines=vm.batchLines.toMutableList().apply {
                            set(i,line.substringBefore("//").substringBefore('@').trim()+" @"+category+suffix)
                        }
                    }
                }
                if(rows.size>1) TextButton(onClick={ vm.batchLines=vm.batchLines.filterIndexed { j,_ -> j!=i } }) { Text("Skip") }
            }
            if(warnings.isNotEmpty()) {
                Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(checked=reviewed,onCheckedChange={reviewed=it},enabled=!vm.busy)
                    Label("已核對 ${warnings.size} 筆可能重複的交易，仍要入帳",amber,13)
                }
            }
            Button(enabled=!vm.busy && rows.all { it.isSuccess } && (warnings.isEmpty() || reviewed),
                onClick={vm.confirmBatch(rows.map { it.getOrThrow() })}) { Text("Confirm · ${rows.size}") }
        }
    }
}

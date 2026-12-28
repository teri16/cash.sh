package dev.teriri.ledger

import androidx.compose.foundation.*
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
    Label(name,blue,14,Modifier.clickable(enabled=enabled,onClick=action)
        .padding(horizontal=9.dp,vertical=10.dp))
}

@Composable
fun Toolbar(vm:CashModel, book:Book) {
    val prefix=vm.input.trimStart()
    val suggestions=remember(book,prefix) {
        if(prefix.isBlank()) emptyList() else {
            val matches=(commands+book.aliases.keys).filter { it.startsWith(prefix,true) && it!=prefix }
            matches.filterNot { it.substringBefore(' ') in hiddenKeys }.distinct().take(10)
        }
    }
    fun append(text:String) { vm.input=(vm.input+text).take(1200) }
    if(suggestions.isNotEmpty()) {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            suggestions.forEach { s -> Key(s,!vm.busy) { vm.input=s } }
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
                            if(key=="Tab") vm.input=(suggestions.firstOrNull() ?: vm.input).trimEnd()+" "
                            else append(key)
                        }
                    }
                    Key("Clear",!vm.busy) { vm.input="" }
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
            vm.history.forEachIndexed { i,cmd ->
                if(cmd.contains(vm.input,true)) Label("${i+1}  $cmd",blue,14,
                    Modifier.fillMaxWidth().clickable { vm.input=""; vm.panel=""; vm.settingsOpen=false; vm.replay(cmd) }.padding(8.dp))
            }
            if(vm.history.isEmpty()) Label("尚無指令紀錄",muted)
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
            val rows=remember(vm.batchLines) { vm.batchLines.map { runCatching { vm.parseBatch(it) } } }
            vm.batchLines.forEachIndexed { i,line ->
                Field("第 ${i+1} 筆",line) { value -> vm.batchLines=vm.batchLines.toMutableList().apply { set(i,value) } }
                val row=rows[i].getOrNull()
                if(row!=null) {
                    Label(row.date+"  "+row.line(),mint,13)
                    if(remember(rows,vm.book,i) { vm.book!!.entries.any(row::resembles) ||
                        rows.take(i).any { it.getOrNull()?.resembles(row)==true } })
                        Label("可能重複記帳，請核對",amber,13)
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
            Button(enabled=!vm.busy && rows.all { it.isSuccess },onClick=vm::confirmBatch) { Text("Confirm · ${rows.size}") }
        }
    }
}

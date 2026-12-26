package dev.teriri.ledger

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.DateTimeException
import java.time.LocalDate
import java.text.NumberFormat
import java.util.Locale

fun Long.money() = NumberFormat.getIntegerInstance(Locale.US).format(this)
fun Entry.line() = item + "  " + category + "  " + (if (income) "+" else "−") + amount.money()

class CashModel(app: Application): AndroidViewModel(app) {
    private val database = lazy { openLedger(app) }
    private val db by database
    override fun onCleared() {
        if (database.isInitialized()) db.close()
    }
    private val resolver = app.contentResolver
    var book by mutableStateOf<Book?>(null)
    var ready by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var input by mutableStateOf("")
    var error by mutableStateOf("")
    var panel by mutableStateOf("")
    var draft by mutableStateOf<Entry?>(null)
    var restore by mutableStateOf<Book?>(null)
    var previousLines by mutableStateOf(listOf<String>())
    var filter by mutableStateOf("ls")
    var history by mutableStateOf(listOf<String>())
    private var cursor = -1
    var batchLines by mutableStateOf(listOf<String>())
    var toDelete by mutableStateOf(listOf<Entry>())
    var shortcuts by mutableStateOf(defaultKeys)
    private val writes = kotlinx.coroutines.channels.Channel<Session>(kotlinx.coroutines.channels.Channel.CONFLATED)
    fun persist() {
        if (ready) writes.trySend(Session(day.toString(),history,messages,previousLines,filter,visible))
    }
    fun navigate(step:Int) {
        cursor=(cursor+step).coerceIn(-1,history.lastIndex)
        input=history.getOrNull(cursor).orEmpty()
    }
    fun replay(raw:String) {
        val expanded=runCatching { expand(raw,book!!.aliases) }.getOrDefault("")
        if(eligibleReplay(expanded)) submit(raw) else input=raw
    }
    fun toolbar(keys:List<String>) {
        run {
            db.journal().write(TerminalRecord("toolbar",Json.encodeToString(keys)))
            "✓ 已更新快捷列"
        }
    }
    var day by mutableStateOf(LocalDate.now())
    var visible by mutableStateOf(true)
    var messages by mutableStateOf(listOf<String>())
    private var old: Entry? = null
    val rows get() = query(book?.entries.orEmpty(),filter,day)
    init {
        viewModelScope.launch(Dispatchers.IO) {
            for (snapshot in writes) {
                try {
                    db.journal().write(TerminalRecord("session",Json.encodeToString(snapshot)))
                } catch (_:Exception) {
                    withContext(Dispatchers.Main) { error="歷史紀錄儲存失敗" }
                }
            }
        }
        run("無法開啟加密帳本，請勿清除應用程式資料") { db.load()?.validate(); null }
        viewModelScope.launch {
            while (true) {
                delay(15000)
                if (day != LocalDate.now()) {
                    day = LocalDate.now()
                    home()
                }
            }
        }
    }

    private fun run(failure: String = "操作失敗，請重試", action: () -> String?) {
        if (busy) return
        busy = true
        error = ""
        viewModelScope.launch {
            try {
                val first = !ready
                val (notice, next, saved) = withContext(Dispatchers.IO) {
                    val result = action()
                    val session = if(first) db.journal().read("session")?.let { Json.decodeFromString<Session>(it) } else null
                    val keys = db.journal().read("toolbar")?.let { Json.decodeFromString<List<String>>(it) } ?: defaultKeys
                    Triple(result, db.load(), session to keys)
                }
                book = next
                shortcuts=saved.second
                saved.first?.let { state ->
                    history=state.history.take(100)
                    if (state.date==day.toString()) {
                        visible=state.visible
                        messages=state.lines.takeLast(200)
                        previousLines=state.previous.takeLast(200-messages.size)
                        filter=state.filter
                    }
                }
                ready = true
                if (notice != null) {
                    input = ""
                    panel = ""
                    if(notice.startsWith("✓ 已還原")) { history=emptyList(); home() }
                    log(notice)
                }
            } catch (e: Exception) {
                error = if (e is IllegalArgumentException && failure == "操作失敗，請重試")
                    e.message ?: failure else failure
            } finally { busy = false }
        }
    }

    fun log(line: String) {
        messages = (messages + line.lines()).takeLast(200)
        previousLines=previousLines.takeLast(200-messages.size)
        persist()
    }
    fun home() { previousLines=emptyList(); messages = emptyList(); visible = true; filter = "ls"; persist() }
    fun setup(settings: Settings) = run {
        check(db.load() == null)
        db.replace(Book(settings))
        "✓ 帳本已建立 · 試試 早餐 50 或 help"
    }

    fun edit(row: Entry) {
        old = row
        draft = row
        panel = "編輯交易"
    }

    fun save(e: Entry, confirmed: Boolean = false) {
        if (!e.income && e.amount > book!!.settings.limit && !confirmed) {
            draft = e
            panel = "超過單筆支出門檻"
            return
        }
        val previous = old
        run {
            db.modify(previous, e)
            "✓ " + e.line()
        }
    }

    fun delete(e: Entry) = run {
        db.modify(e, null)
        "✓ 已刪除 " + e.item + " · undo 可復原"
    }

    fun parseBatch(line:String):Entry {
        val entry=datedEntry(expand(line.trim(),book!!.aliases),book!!,day)
        checkInput(entry.item.isNotBlank(),"缺少品項")
        checkInput(entry.category.isNotBlank(),"請加上 @分類")
        return entry
    }

    fun confirmBatch() {
        val items=batchLines.map { parseBatch(it) }
        run {
            db.batch(emptyList(),items)
            "✓ 已新增 ${items.size} 筆 · 合計 ${items.sumOf { it.delta }.money()}"
        }
    }

    fun confirmDelete() {
        val list=toDelete
        run {
            db.batch(list,emptyList())
            "✓ 已刪除 ${list.size} 筆 · undo 可整批復原"
        }
    }

    private fun aliases(map:Map<String,String>) {
        checkInput(map.size<=100,"別名最多 100 個")
        map.keys.forEach { expand(it,map) }
        run {
            db.journal().write(TerminalRecord("aliases",Json.encodeToString(map)))
            "✓ 已更新別名"
        }
    }

    fun submit(raw:String=input) {
        val current=book ?: return
        if (busy || raw.isBlank()) return
        val entered=raw.trim()
        error=""
        try {
            if (entered=="!!" || entered.matches(Regex("![0-9]+"))) {
                val n=if(entered=="!!") 1 else entered.drop(1).toIntOrNull() ?: 0
                replay(requireNotNull(history.getOrNull(n-1)) { "找不到歷史指令" })
                return
            }
            val cmd=expand(entered,current.aliases)
            val verb=cmd.substringBefore(' ')
            val arg=cmd.substringAfter(' ',"").trim()
            if(verb!="history") history=(listOf(entered)+history).take(100)
            cursor=-1
            if(verb!="history" && verb!="ls" && verb!="find" && cmd!="clear" && cmd!="cls") log("❯ "+entered)
            if(verb in listOf("edit","rm","cp")) checkInput(visible,"請先查詢交易")
            when {
                cmd=="home" || cmd=="overview" -> home()
                verb=="ls" || verb=="find" -> {
                    checkInput(cmd!="find","請輸入搜尋字詞")
                    query(current.entries,cmd,day)
                    val prior=if(visible) listOf("❯ "+filter)+rows.takeLast(100).map { it.date+"  "+it.line() } else emptyList()
                    previousLines=(previousLines+prior+messages).takeLast(200)
                    messages=emptyList()
                    filter=cmd
                    visible=true
                    persist()
                }
                cmd=="clear" || cmd=="cls" -> { previousLines=emptyList(); messages=emptyList(); visible=false; persist() }
                cmd=="version" || cmd=="about" -> log("cash.sh  0.2.0 · TWD")
                verb=="help" -> log(helpText)
                cmd=="asset" -> log("總資產  "+current.assets.money())
                cmd=="cat" -> log((expenseCategories+incomeCategories+current.entries.map { it.category }).distinct().joinToString(" · "))
                cmd=="backup" -> panel="本地備份"
                cmd=="restore" -> panel="還原備份"
                cmd=="budget" -> panel="每月預算"
                cmd=="config" -> panel="快捷列"
                cmd=="history clear" -> { history=emptyList(); persist() }
                verb=="history" -> { input=arg; panel="指令歷史"; return }
                cmd=="rule" || cmd=="rule ls" -> log(current.rules.entries.joinToString("\n") { it.key+" → "+it.value }.ifBlank { "尚未學習分類" })
                verb=="rule" -> {
                    val parts=arg.split(' ')
                    checkInput((parts.size==3 && parts[0]=="add") || (parts.size==2 && parts[0]=="rm"),"格式：rule add 品項 分類 或 rule rm 品項")
                    val key=if(parts[1].startsWith("+")) parts[1] else "-"+parts[1]
                    val rules=if(parts[0]=="add") current.rules+(key to parts[2]) else current.rules-key
                    current.copy(rules=rules).validate()
                    run {
                        db.journal().write(TerminalRecord("rules",Json.encodeToString(rules)))
                        "✓ 已更新分類規則"
                    }
                }
                cmd=="alias" -> log(current.aliases.entries.joinToString("\n") { it.key+" → "+it.value }.ifBlank { "尚未設定別名" })
                verb=="alias" -> {
                    val name=arg.substringBefore(' ')
                    val body=arg.substringAfter(' ',"").trim()
                    checkInput(validAlias(name,body),"格式：alias cf 咖啡 65，名稱不可與指令相同")
                    aliases(current.aliases+(name to body))
                }
                verb=="unalias" -> { checkInput(arg in current.aliases,"找不到別名"); aliases(current.aliases-arg) }
                cmd.startsWith("=") -> log("= "+Calculator(cmd.drop(1)).display())
                cmd=="undo" || cmd=="redo" -> run {
                    db.travel(cmd=="redo")
                    if(cmd=="undo") "✓ 已復原" else "✓ 已重做"
                }
                verb=="rm" -> {
                    val list=selectedRows(arg,rows)
                    if(list.size==1) delete(list.single()) else { toDelete=list; panel="確認刪除多筆" }
                }
                verb=="edit" || verb=="cp" -> {
                    val n=arg.substringBefore(' ').toIntOrNull() ?: 0
                    val row=requireNotNull(rows.getOrNull(n-1)) { "請指定目前清單的編號" }
                    if(verb=="cp") {
                        checkInput(' ' !in arg,"請輸入 cp 編號")
                        old=null
                        save(row.copy(id=java.util.UUID.randomUUID().toString(), time=java.time.LocalDateTime.now().toString(),date=day.toString()))
                    } else {
                        val value=arg.substringAfter(' ',"").trim()
                        edit(when {
                            value.isBlank() -> row
                            value.startsWith("@") -> row.copy(category=value.drop(1))
                            value.none { it.isDigit() } -> row.copy(item=value)
                            else -> parseEntry(value,current,row)
                        })
                        old=row
                    }
                }
                verb in reserved && verb!="add" -> error="指令參數有誤或功能尚未開放"
                ';' in cmd || '；' in cmd -> {
                    val parts=cmd.split(';','；').map { it.trim() }
                    checkInput(parts.size<=30,"一次最多 30 筆")
                    batchLines=parts
                    panel="批次記帳"
                }
                else -> {
                    old=null
                    val row=datedEntry(cmd,current,day)
                    if(row.item.isBlank() || row.category.isBlank()) {
                        draft=row
                        panel="新增交易"
                    } else save(row)
                }
            }
            if(!busy && error.isBlank()) input=""
        } catch (e:IllegalArgumentException) { error=e.message ?: "請檢查輸入" }
        catch (_:DateTimeException) { error="日期或時間無效" }
    }

    fun budget(value: Long?) = run {
        val settings = requireNotNull(db.load()).settings
        db.journal().save(settings.copy(budget=value))
        "✓ 預算設定已更新"
    }

    fun export(uri: Uri, password: String) = run("無法寫入備份，請確認剩餘空間及權限") {
        val bytes = Backup.export(requireNotNull(db.load()), password)
        require(bytes.size <= 32*1024*1024)
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        "✓ 已匯出加密備份"
    }

    fun preview(uri: Uri, password: String) {
        if (busy) return
        busy = true
        error = ""
        viewModelScope.launch {
            try {
                restore = withContext(Dispatchers.IO) {
                    val bytes = java.io.ByteArrayOutputStream()
                    requireNotNull(resolver.openInputStream(uri)).use { stream ->
                        val buf = ByteArray(8192)
                        while (true) {
                            val n = stream.read(buf)
                            if (n < 0) break
                            require(bytes.size() + n <= 32*1024*1024)
                            bytes.write(buf,0,n)
                        }
                    }
                    Backup.read(bytes.toByteArray(),password)
                }
                panel = "確認覆蓋"
            } catch (_: Exception) { error = "無法還原，請檢查密碼、版本或檔案完整性" }
            finally { busy = false }
        }
    }

    fun importBook() {
        val snapshot = requireNotNull(restore)
        home()
        run {
            db.replace(snapshot)
            "✓ 已還原 " + snapshot.entries.size + " 筆交易"
        }
    }
}

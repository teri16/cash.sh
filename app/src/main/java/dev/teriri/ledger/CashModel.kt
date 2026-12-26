package dev.teriri.ledger

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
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
    var month by mutableStateOf(false)
    var day by mutableStateOf(LocalDate.now())
    var visible by mutableStateOf(true)
    var messages by mutableStateOf(listOf<String>())
    private var old: Entry? = null
    val rows get() = book?.entries.orEmpty().filter {
        if (month) it.date.startsWith(day.toString().take(7)) else it.date == day.toString()
    }

    init {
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
                val (notice, next) = withContext(Dispatchers.IO) {
                    val result = action()
                    result to db.load()
                }
                book = next
                ready = true
                if (notice != null) {
                    input = ""
                    panel = ""
                    log(notice)
                }
            } catch (e: Exception) {
                error = if (e is IllegalArgumentException && failure == "操作失敗，請重試")
                    e.message ?: failure else failure
            } finally { busy = false }
        }
    }

    fun log(line: String) { messages = (messages + line.lines()).takeLast(200) }
    fun home() { messages = emptyList(); visible = true; month = false }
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

    fun submit(raw: String = input) {
        val current = book ?: return
        if (busy) return
        val cmd = raw.trim()
        error = ""
        try {
            val arg = cmd.substringAfter(' ', "")
            val verb = cmd.substringBefore(' ')
            if (verb in setOf("rm","edit","cp")) checkInput(visible && arg.isNotBlank(), "請先執行 ls，再指定交易編號")
            if (verb == "cp") checkInput(arg.all { it.isDigit() }, "請輸入 cp 編號")
            if (verb in setOf("budget","asset","sub","stat","find","ls","refund","config","alias","cat","history","backup","restore","undo","redo","help","clear","version","home","overview") && arg.isNotEmpty()) {
                checkInput(cmd == "ls m" || cmd == "ls today", "此版本尚未支援這個指令參數")
            }
            val index = arg.substringBefore(' ').toIntOrNull()
            fun selected() = requireNotNull(index?.let { rows.getOrNull(it-1) }) { "請指定目前清單的編號" }
            when (cmd) {
                "" -> return
                "home","overview" -> home()
                "ls","ls today","ls m" -> { home(); month = cmd == "ls m" }
                "clear" -> { visible = false; messages = emptyList() }
                "version" -> log("cash.sh  0.1.0 · TWD")
                "help" -> log("""❯ help
早餐 50 · +45000 薪水 · 飲料 65*2
午餐 100 @餐飲 //備註
ls 今日 · ls m 本月 · home 總覽
edit 1 編輯 · rm 1 刪除 · cp 1 複製
undo 復原 · redo 重做 · budget 預算
backup 備份 · restore 還原 · clear 清空""")
                "backup" -> panel = "本地備份"
                "restore" -> panel = "還原備份"
                "budget" -> panel = "每月預算"
                "undo","redo" -> run {
                    db.travel(cmd == "redo")
                    if (cmd == "undo") "✓ 已復原" else "✓ 已重做"
                }
                else -> {
                    if (cmd.startsWith("rm ")) {
                        checkInput(index != null && arg == index.toString().padStart(arg.length, '0'), "每次請刪除一筆")
                        delete(selected())
                    } else if (cmd.startsWith("edit ") || cmd.startsWith("cp ")) {
                        val row = selected()
                        if (cmd.startsWith("cp ")) {
                            old = null
                            save(row.copy(id=java.util.UUID.randomUUID().toString(),
                                time=java.time.LocalDateTime.now().toString(), date=day.toString()))
                        } else if (' ' in arg) {
                            old = row
                            val value = arg.substringAfter(' ').trim()
                            val changed = when {
                                value.startsWith("@") -> row.copy(category=value.drop(1))
                                value.none { it.isDigit() } -> row.copy(item=value)
                                else -> parseEntry(value,current,row)
                            }
                            edit(changed)
                            old = row
                        } else edit(row)
                    } else {
                        old = null
                        val row = parseEntry(cmd, current)
                        if (row.item.isBlank() || row.category.isBlank()) {
                            draft = row
                            panel = "新增交易"
                        } else save(row)
                    }
                }
            }
            if (!busy) input = ""
        } catch (e: IllegalArgumentException) { error = e.message ?: "請檢查輸入" }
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

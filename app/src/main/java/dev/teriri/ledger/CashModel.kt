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
import java.time.LocalDateTime
import java.text.NumberFormat
import java.util.Locale

// NumberFormat is not thread-safe; give each thread one cached instance instead of
// rebuilding it (with its locale data) on every amount rendered.
private val amountFormat = ThreadLocal.withInitial { NumberFormat.getIntegerInstance(Locale.US) }
fun Long.money() = amountFormat.get()!!.format(this)
fun Entry.line() = category + (if(memo.isBlank()) "" else "  "+memo) + "  " + (if (income) "+" else "−") + amount.money()

class CashModel(app: Application): AndroidViewModel(app) {
    private val database = lazy { openLedger(app) }
    private val db by database
    internal suspend fun <T> driveDb(block:(LedgerDb)->T):T=withContext(Dispatchers.IO) { block(db) }
    override fun onCleared() {
        if (database.isInitialized()) db.close()
    }
    private val resolver = app.contentResolver
    var book by mutableStateOf<Book?>(null)
    var ready by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var input by mutableStateOf("")
    var error by mutableStateOf("")
    var settingsOpen by mutableStateOf(false)
    var panel by mutableStateOf("")
    var draft by mutableStateOf<Entry?>(null)
    var restore by mutableStateOf<Book?>(null)
    var previousIds by mutableStateOf(listOf<String>())
    var previousLines by mutableStateOf(listOf<String>())
    var cloudWarning by mutableStateOf(false)
    var reportCommand by mutableStateOf("stat")
    var reportFormat by mutableStateOf("csv")
    fun writeReport(uri:Uri) {
        val selected=book ?: return
        val cmd=reportCommand
        val format=reportFormat
        run("報表匯出失敗，請檢查檔案權限") {
            val report=selected.report(cmd,day)
            requireNotNull(resolver.openOutputStream(uri,"wt")).use { report.write(format,it) }
            "✓ 已匯出 "+format.uppercase()+" · "+report.rows.size+" 筆"
        }
    }

    var askText by mutableStateOf("")
    var accept:()->Unit={}

    fun ask(title:String,detail:String,confirm:()->Unit) {
        askText=title+"\n"+detail
        accept=confirm
        panel="財務確認"
    }
    fun change(message:String, transform:(Book)->Book) = run {
        db.changeFinance(transform)
        message
    }
    fun addCredit(credit:Entry)=run {
        db.modify(null,credit)
        "✓ 已退款 "+credit.amount.money()
    }
    fun limit(amount:Long)=run {
        db.journal().save(requireNotNull(db.journal().settings()).copy(limit=amount))
        "✓ 已更新支出門檻"
    }
    var filter by mutableStateOf("ls")
    var history by mutableStateOf(listOf<String>())
    private var cursor = -1
    var batchLines by mutableStateOf(listOf<String>())
    var toDelete by mutableStateOf(listOf<Entry>())
    var shortcuts by mutableStateOf(defaultKeys)
    private val writes = kotlinx.coroutines.channels.Channel<Session>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private val historyJump = Regex("![0-9]+")
    fun persist() {
        if (ready) writes.trySend(Session(day.toString(),history,messages,previousLines,filter,visible,previousIds))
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
    // Share the displayed selection with edit, copy and delete until a query input changes.
    val rows by derivedStateOf {
        val current=book
        query(current?.entries.orEmpty(),filter,day,current?.finance?.prefs?.week ?: 7,current?.finance?.deleted.orEmpty())
    }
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
        scheduleCheck(app)
        run("無法開啟加密帳本，請勿清除應用程式資料") { db.load(); null }
    }

    private fun run(failure: String = "操作失敗，請重試", action: () -> String?) {
        if (busy) return
        busy = true
        error = ""
        viewModelScope.launch {
            try {
                val first = !ready
                var alerts = ""
                val (notice, next, saved) = withContext(Dispatchers.IO) {
                    val result = action()
                    var latest:Book?=null
                    alerts=try { db.processDue(getApplication()) { latest=it } }
                    catch(e:Exception) {
                        if(result==null && first) throw e
                        latest=db.load()
                        "! 排程檢查失敗，請重新開啟帳本核對待付款"
                    }
                    val session = if(first) runCatching {
                        db.journal().read("session")?.let { Json.decodeFromString<Session>(it) }
                    }.getOrNull() else null
                    cloudWarning=runCatching { db.cloud().let { it.enabled && it.failed } }.getOrDefault(true)
                    val next=latest
                    val keys=next?.toolbar.orEmpty().ifEmpty { defaultKeys }
                    val ctx=getApplication<Application>()
                    if(next!=null) runCatching { ctx.drawWidgets(next); ctx.remind(next) }
                    Triple(result, next, session to keys)
                }
                book = next
                val effective=next?.finance?.today() ?: LocalDate.now()
                if(effective!=day) { day=effective; home() }
                shortcuts=activeKeys(saved.second)
                saved.first?.let { state ->
                    history=state.history.take(100)
                    if (state.date==day.toString()) {
                        visible=state.visible
                        messages=state.lines.takeLast(200)
                        previousLines=state.previous.takeLast(200-messages.size)
                        previousIds=state.previousIds.takeLast(previousLines.size).takeIf { it.size==previousLines.size } ?: List(previousLines.size){""}
                        filter=runCatching { query(emptyList(),state.filter,day,next?.finance?.prefs?.week ?: 7); state.filter }.getOrDefault("ls")
                    }
                }
                ready = true
                if (notice != null) {
                    input = ""
                    if(quickActive && notice.startsWith("✓ ")) quickSaved=true
                    panel = ""
                    if(notice.startsWith("✓ 已還原")) { settingsOpen=false; history=emptyList(); restore=null; home() }
                    log(notice)
                }
                if(alerts.isNotEmpty() && (first || notice!=null || !messages.contains(alerts))) log(alerts)
            } catch (e: Exception) {
                error = if(e is BackupTooLarge) e.message.orEmpty() else if (e is IllegalArgumentException && failure == "操作失敗，請重試")
                    e.message ?: failure else failure
            } finally { busy = false }
        }
    }

    fun log(line: String) {
        messages = (messages + line.lines()).takeLast(200)
        previousLines=previousLines.takeLast(200-messages.size)
        previousIds=previousIds.takeLast(previousLines.size)
        persist()
    }
    fun home() { previousLines=emptyList(); previousIds=emptyList(); messages = emptyList(); visible = true; filter = "ls"; persist() }
    fun preferences(p:Prefs) = change("✓ 已儲存偏好設定") { it.copy(finance=it.finance.copy(prefs=p)) }

    fun setup(settings: Settings,preferences:Prefs=Prefs()) = run {
        db.runInTransaction {
            check(db.journal().settings()==null)
            db.replace(Book(settings,finance=Finance(prefs=preferences)))
        }
        "✓ 帳本已建立 · 試試 早餐 50 或 help"
    }

    var quickActive=false
    var quickSaved by mutableStateOf(false)
    fun startQuick(row:Entry) {
        old=null
        draft=row
        quickActive=true
        panel="新增交易"
    }
    fun edit(row: Entry) {
        if(row.refundOf!=null) { error="退款請使用 rm 編號 刪除後重建"; return }
        old = row
        draft = row
        panel = "編輯交易"
    }

    fun save(e: Entry, confirmed: Boolean = false) {
        var match: Entry? = null
        if (!confirmed && old == null) {
            val entries = book?.entries.orEmpty()
            // Entries are time-sorted; once the date passes the target no earlier row can resemble it.
            val eTime = LocalDateTime.parse(e.time)
            for (i in entries.indices.reversed()) {
                val other = entries[i]
                if (other.date < e.date) break
                if (resembles(e,eTime,other,LocalDateTime.parse(other.time))) { match = other; break }
            }
        }
        if(match!=null) {
            val warning=if(!e.income && e.amount>book!!.settings.limit) "\n另已超過單筆支出門檻" else ""
            ask("可能重複記帳",e.date+"  "+e.line()+"\n帳本已有 ${match.time.substring(11,16)} 的相同交易（兩分鐘內），仍要新增嗎？"+warning) { save(e,true) }
            return
        }
        if (!e.income && e.amount > book!!.settings.limit && !confirmed) {
            draft = e
            panel = "超過單筆支出門檻"
            return
        }
        val previous = old
        run {
            val saved=db.modify(previous, e.asCategoryEntry())
            val sum=if(saved.finance.prefs.feedback==0) null else saved.summary(day)
            val notice="✓ "+e.line()
            when(saved.finance.prefs.feedback) {
                0 -> notice
                1 -> notice+"\n今日支出 "+sum!!.today.money()
                else -> notice+"\n"+e.date+" "+e.time.substring(11,16)+"\n今日支出 "+sum!!.today.money()+" · 帳本餘額 "+sum.assets.money()
            }
        }
    }

    fun delete(e: Entry) = run {
        db.modify(e, null)
        "✓ 已刪除 " + e.category + " · undo 可復原"
    }

    fun parseBatch(line:String):Entry {
        val raw=expand(line.trim(),book!!.aliases)
        val entry=datedEntry(raw,book!!,day)
        checkInput(!book!!.needsCategory(entry,raw),"請確認分類，或加上 @分類")
        return entry.asCategoryEntry()
    }

    fun confirmBatch(items:List<Entry>) {
        if(busy || items.isEmpty() || items.size!=batchLines.size) return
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

    var auditResult by mutableStateOf("")
    fun audit() {
        if(busy) return
        busy=true
        error=""
        auditResult="正在檢查帳本…"
        panel="帳本檢查"
        viewModelScope.launch {
            try { auditResult=withContext(Dispatchers.IO) { db.audit() } }
            catch(e:CancellationException) { throw e }
            catch(_:Exception) { auditResult="無法完成帳本檢查。請保留原始資料，核對最近可用的備份。" }
            finally { busy=false }
        }
    }

    fun submit(raw:String=input) {
        val current=book ?: return
        if (busy || raw.isBlank()) return
        val entered=raw.trim()
        error=""
        try {
            if (entered=="!!" || entered.matches(historyJump)) {
                val n=if(entered=="!!") 1 else entered.drop(1).toIntOrNull() ?: 0
                replay(requireNotNull(history.getOrNull(n-1)) { "找不到歷史指令" })
                return
            }
            if(entered.startsWith('!')) {
                input=entered.drop(1).trim()
                panel="指令歷史"
                return
            }
            val cmd=if(entered=="set") entered else expand(entered,current.aliases)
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
                    query(emptyList(),cmd,day,current.finance.prefs.week)
                    val shown=if(visible) rows.takeLast(100) else emptyList()
                    val prior=if(visible) listOf("❯ "+filter)+shown.map { it.date+"  "+it.line() } else emptyList()
                    previousLines=(previousLines+prior+messages).takeLast(200)
                    previousIds=(previousIds+List(if(visible) 1 else 0){""}+shown.map { it.id }+List(messages.size){""}).takeLast(200)
                    messages=emptyList()
                    filter=cmd
                    visible=true
                    persist()
                }
                cmd=="clear" || cmd=="cls" -> { previousLines=emptyList(); previousIds=emptyList(); messages=emptyList(); visible=false; persist() }
                cmd=="audit" -> { input=""; audit() }
                cmd=="version" || cmd=="about" -> log("cash.sh  "+BuildConfig.VERSION_NAME+" · TWD")
                cmd=="sub" -> panel="定期與預定收支"
                cmd=="stat" -> panel="統計分析"
                verb in listOf("asset","refund","sub","budget","limit","cutoff") || futureInput(cmd,day) -> financeCommand(cmd,current)
                verb=="stat" -> {
                    val report=current.report(cmd,day)
                    reportCommand=cmd
                    if(report.lines.size>200) panel="完整報表" else log(report.lines.joinToString("\n"))
                }
                verb=="export" -> { settingsOpen=true; log("請從 set → 備份與資料 → 報表匯出 選擇格式") }
                verb=="help" -> log(helpText)

                cmd=="cat" -> log("支出 "+current.categories(false).joinToString(" · ")+"\n收入 "+current.categories(true).joinToString(" · "))
                verb=="cat" -> {
                    val args=arg.split(' ')
                    val income=args.getOrNull(1)=="+"
                    checkInput(args.getOrNull(1) in listOf("+","-"),"cat add - 美食 或 cat mv - 餐飲 美食")
                    val p=current.finance.prefs
                    if(args.first()=="add" && args.size==3) {
                        val names=(current.categories(income)+args[2]).distinct()
                        preferences(if(income) p.copy(incomeOptions=names) else p.copy(categories=names))
                    } else {
                        checkInput(args.first() in listOf("mv","rm") && args.size==4,"請指定替代分類，例如 cat rm - 餐飲 美食")
                        val from=args[2]
                        val to=args[3]
                        val count=current.entries.count { (it.income && it.refundOf==null)==income && it.category==from }
                        ask("移動分類","$from → $to · $count 筆交易，含關聯排程及復原紀錄。此操作無法 undo。") {
                            run { db.moveCategory(income,from,to); "✓ 已移動分類" }
                        }
                    }
                }
                cmd=="set" -> settingsOpen=true
                cmd=="android" -> panel="Android 設定"
                cmd=="zero" -> change("✓ 已更新無消費標記") { b ->
                    val date=day.toString()
                    checkInput(b.entries.none { it.date==date && !it.income && !it.recurring },"今日已有支出")
                    val days=b.finance.noSpend
                    b.copy(finance=b.finance.copy(noSpend=if(date in days) days-date else days+date))
                }
                cmd=="privacy" -> panel="隱私"
                verb in legacyBackupKeys -> {
                    settingsOpen=true
                    log("請從 set → 備份與資料 使用備份或還原")
                }

                cmd=="config toolbar" -> panel="快捷列"
                cmd=="config" -> panel="系統設定"
                cmd=="config reset" -> ask("重設外觀","保留帳目與預算") { preferences(Prefs(categories=current.finance.prefs.categories,incomeOptions=current.finance.prefs.incomeOptions)) }
                verb=="config" -> preferences(current.finance.prefs.config(arg.substringBefore(' '),arg.substringAfter(' ',"")))
                cmd=="history clear" -> { history=emptyList(); persist() }
                verb=="history" -> { input=arg; panel="指令歷史"; return }
                cmd=="rule" || cmd=="rule ls" -> log(current.rules.entries.joinToString("\n") { it.key+" → "+it.value }.ifBlank { "尚未學習分類" })
                verb=="rule" -> {
                    val parts=arg.split(' ')
                    checkInput((parts.size==3 && parts[0]=="add") || (parts.size==2 && parts[0]=="rm"),"格式：rule add 備註 分類 或 rule rm 備註")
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
                    checkInput(row.refundOf==null,"退款請使用 rm 編號 刪除後重建")
                    if(verb=="cp") {
                        checkInput(' ' !in arg,"請輸入 cp 編號")
                        old=null
                        save(row.copy(scheduleKey=null,recurring=false,id=java.util.UUID.randomUUID().toString(), time=java.time.LocalDateTime.now().toString(),date=day.toString()))
                    } else {
                        val value=arg.substringAfter(' ',"").trim()
                        edit(when {
                            value.isBlank() -> row
                            value.startsWith("@") -> row.copy(category=value.drop(1))
                            value.none { it.isDigit() } -> row.copy(item="",note=value)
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
                    if(current.needsCategory(row,cmd)) {
                        draft=row
                        panel="新增交易"
                    } else save(row)
                }
            }
            if(!busy && error.isBlank()) input=""
        } catch (e:IllegalArgumentException) { error=e.message ?: "請檢查輸入" }
        catch (_:DateTimeException) { error="日期或時間無效" }
    }

    fun budget(value: Long?,next:Boolean=false) {
        val month=java.time.YearMonth.from(day).plusMonths(if(next) 1 else 0)
        change("✓ 預算設定已更新 · "+month) {
            val f=it.finance
            val keep=if(it.budget(month.atDay(1))==value) f.warned else f.warned.filterNot {
                key -> key.startsWith("$month/") && key.substringAfter('/').toIntOrNull()!=null
            }.toSet()
            it.copy(finance=f.copy(budgets=f.budgets+(month.toString() to value),warned=keep))
        }
    }

    fun export(uri: Uri, password: String?) = run("無法寫入備份，請確認剩餘空間及權限") {
        val bytes = Backup.manual(db.runInTransaction<Book> { requireNotNull(db.load()) }, password)
        require(bytes.size <= BACKUP_LIMIT)
        requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        val verified=runCatching { resolver.openInputStream(uri)?.use { it.matchesBackup(bytes) } }.getOrNull()
        when(verified) {
            true -> if(password==null) "✓ 已驗證未加密備份" else "✓ 已驗證加密備份"
            false -> "! 寫入內容不完整，請改用其他位置重新備份"
            null -> "! 已寫入但無法讀回驗證，請透過還原預覽確認"
        }
    }

    fun preview(uri: Uri, password: String?) {
        if (busy) return
        restore=null
        busy = true
        error = ""
        viewModelScope.launch {
            try {
                restore = withContext(Dispatchers.IO) {
                    val bytes=requireNotNull(resolver.openInputStream(uri)).use { it.bounded(BACKUP_LIMIT) }
                    Backup.manualRead(bytes,password)
                }
                panel = "確認覆蓋"
            } catch(e:BackupTooLarge) { error=e.message.orEmpty() }
            catch (_: Exception) { error = "無法還原，請檢查密碼、版本或檔案完整性" }
            finally { busy = false }
        }
    }

    suspend fun vaultHealth()=withContext(Dispatchers.IO) {
        val dao=db.journal()
        val failure=dao.read("vaultFailure").orEmpty()
        val last=dao.read("vaultVerified")?.toLongOrNull()
        val status=when {
            last==null -> "尚無驗證紀錄"
            getApplication<android.app.Application>().versions().none { it.name=="$last.ledger" && it.length()>50 } -> "上次備份檔遺失，請重新備份"
            else -> "上次驗證 "+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(last))
        }
        listOf(failure,status).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    suspend fun vaultSettings()=withContext(Dispatchers.IO) {
        val dao=db.journal()
        Triple(dao.read("vaultPassword")!=null,dao.read("vaultDays") ?: "7",dao.read("vaultKeep") ?: "5")
    }
    fun vault(password:String,days:String,keep:String)=run {
        db.runInTransaction {
            val dao=db.journal()
            dao.write(TerminalRecord("vaultVerified",""))
            dao.write(TerminalRecord("vaultFailure",""))
            if(password.isEmpty()) dao.removeVault()
            else {
                dao.write(TerminalRecord("vaultPassword",password))
                dao.write(TerminalRecord("vaultDays",days.toInt().toString()))
                dao.write(TerminalRecord("vaultKeep",keep.toInt().toString()))
            }
        }
        db.snapshot(getApplication(),true)
        if(password.isEmpty()) "✓ 已停用自動備份" else "✓ 已建立並驗證加密備份"
    }
    fun localPreview(file:java.io.File,password:String) {
        if(busy) return
        error=""
        restore=null
        busy=true
        viewModelScope.launch {
            try {
                restore=withContext(Dispatchers.IO){Backup.read(file.inputStream().use { it.bounded(BACKUP_LIMIT) },password)}
                panel="確認覆蓋"
            } catch(e:BackupTooLarge) { error=e.message.orEmpty() }
            catch(_:Exception){ error="請確認備份密碼及檔案完整性" }
            finally { busy=false }
        }
    }

    fun importBook(preferBackup:Boolean?=null,safety:String?=null,restoreDeleted:Boolean=false) {
        val snapshot = requireNotNull(restore)
        val reviewed=book
        run {
            val count=db.runInTransaction<Int> {
                val original=db.load()
                checkInput(original==reviewed,"帳本已變動，請重新預覽")
                val next=if(preferBackup==null) snapshot else requireNotNull(original).merge(snapshot,preferBackup,restoreDeleted)
                if(safety!=null && original!=null) getApplication<Application>().beforeRestore(original,safety)
                db.replace(next)
                next.entries.size
            }
            val stopped=runCatching { getApplication<Application>().scheduleDrive(DriveSettings()) }.isSuccess
            "✓ 已還原（請重新設定自動備份） " + count + " 筆交易"+if(stopped) "" else "\n! 請核對雲端排程狀態"
        }
    }
}

package dev.teriri.ledger

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp

// 收入／支出旗標與主題清單只建一次；Editor 與 Setup 重組不再配置。
private val incomeFlags=listOf(false,true)
private val themeNames=themes.keys.toList()
// 匯出格式清單只建一次；匯出面板重組不再配置。
private val reportFormats=listOf("csv","xlsx","txt")
private val reportButtons=reportFormats.map { it to it.uppercase() }
// 收支切換按鈕標籤兩種狀態只建一次；Editor 按鍵重組不再串接。
private val flagLabelsOff=listOf("● 支出","○ 收入")
private val flagLabelsOn=listOf("○ 支出","● 收入")
// 加密與快照開關的兩態標籤只建一次；密碼欄按鍵不再串接。
private val encryptOnLabel="檔案加密：開"
private val encryptOffLabel="檔案加密：關"
private val snapshotOnLabel="先保留本機快照：開"
private val snapshotOffLabel="先保留本機快照：關"
// 建立帳本模式按鈕兩態標籤只建一次。
private val fullModeLabels=listOf(listOf("● Quick","Full"),listOf("Quick","● Full"))

@Composable
fun Field(title:String, text:String, number:Boolean=false, secret:Boolean=false, update:(String)->Unit) {
    // 數字欄以單迴圈收集數字，不再每次按鍵配置 filter 中間清單。
    fun digits(s:String):String {
        val b=StringBuilder(12)
        for(c in s) { if(b.length==12) break; if(c.isDigit()) b.append(c) }
        return b.toString()
    }
    OutlinedTextField(text,{ update(if(number) digits(it) else it.take(if(title=="備註（選填）") 324 else 256)) },
        label={ Text(title) },singleLine=true,modifier=Modifier.fillMaxWidth(),
        keyboardOptions=KeyboardOptions(keyboardType=when {
            secret -> KeyboardType.Password
            number -> KeyboardType.Number
            else -> KeyboardType.Text
        }),
        visualTransformation=if(secret) PasswordVisualTransformation() else VisualTransformation.None)
}

@Composable
fun Setup(vm:CashModel) {
    var full by remember { mutableStateOf(false) }
    var categories by remember { mutableStateOf(expenseCategories.joinToString(" ")) }
    var theme by remember { mutableStateOf("Modern") }
    var opening by remember { mutableStateOf("") }
    var budget by remember { mutableStateOf("") }
    var limit by remember { mutableStateOf("") }
    Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Label("❯ init",blue,18)
        Label("建立本機帳本",size=23)
        Row {
            TextButton(onClick={full=false}) { Text(fullModeLabels[if(full) 1 else 0][0]) }
            TextButton(onClick={full=true}) { Text(fullModeLabels[if(full) 1 else 0][1]) }
        }
        Label("TWD · 金額以整元記錄。收入請在金額前加 +。",muted,14)
        Field("初始資產（可為 0）",opening,true) { opening=it }
        Field("每月預算（選填）",budget,true) { budget=it }
        Field("單筆支出超過多少元時提醒",limit,true) { limit=it }
        if(full) {
            Label("完整設定 · 分類與外觀")
            Field("支出分類，以空格分隔",categories) { categories=it }
            Chips(themeNames) { theme=it }
            Label(remember(theme) { "主題 · "+theme })
        }
        Label("早餐 50   +45000 薪水   = 1000/3",blue,13)
        if(vm.error.isNotEmpty()) Label(vm.error,coral)
        Button(onClick={vm.setup(Settings(opening.toLong(),budget.toLongOrNull(),limit.toLong()),if(full) Prefs(palette=themes.getValue(theme),categories=categories.split(" ").filter(String::isNotBlank).distinct()) else Prefs())},
            enabled=!vm.busy && opening.toLongOrNull()!=null && (limit.toLongOrNull()?:0)>0 &&
                (budget.isBlank() || (budget.toLongOrNull()?:0)>0)) { Text("建立帳本") }
        TextButton(onClick={vm.panel="Google Drive"},enabled=!vm.busy) { Text("從 Google Drive 還原") }
        TextButton(onClick={vm.panel="還原備份"},enabled=!vm.busy) { Text("從本地備份還原") }
    }
}

@Composable
fun Panels(vm:CashModel) {
    val permission=rememberLauncherForActivityResult(RequestPermission()) { }
    var password by remember { mutableStateOf("") }
    var encrypted by remember { mutableStateOf(true) }
    var repeat by remember { mutableStateOf("") }
    val saveReport=rememberLauncherForActivityResult(CreateDocument(when(vm.reportFormat) {
        "csv" -> "text/csv"
        "txt" -> "text/plain"
        else -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    })) { if(it!=null) vm.writeReport(it) }
    val create = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) {
        if (it!=null && (!encrypted || password.length>=8)) vm.export(it,if(encrypted) password else null)
    }
    val pick = rememberLauncherForActivityResult(OpenDocument()) {
        if(it!=null) vm.preview(it,if(encrypted) password else null)
    }
    fun close() {
        if(vm.panel=="指令歷史") vm.input=""
        vm.panel=""
        vm.error=""
        vm.restore=null
        vm.quickActive=false
    }
    AlertDialog(onDismissRequest={ if(!vm.busy) close() },
        title={ Label(remember(vm.panel) { "❯ "+vm.panel },blue,18) },
        text={
            Column(Modifier.verticalScroll(key(vm.panel) { rememberScrollState() }),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                when(vm.panel) {
                    "帳本檢查" -> Label(vm.auditResult)
                    "投資與負債" -> PortfolioPanel(vm,requireNotNull(vm.book))
                    "定期與預定收支" -> SchedulePanel(vm,requireNotNull(vm.book))
                    "完整報表" -> {
                        val lines=remember(vm.book,vm.reportCommand,vm.day) {
                            requireNotNull(vm.book).report(vm.reportCommand,vm.day).lines
                        }
                        // 分頁字串只在報表行變動時重切，面板重組不再重複 chunked＋joinToString。
                        val chunks=remember(lines) { lines.chunked(40).map { it.joinToString("\n") } }
                        chunks.forEach { Label(it,size=13) }
                    }
                    "常用分類與備註" -> FavoritePanel(vm,requireNotNull(vm.book))
                    "統計分析" -> StatPanel(vm,requireNotNull(vm.book))
                    "管理歷史","單筆支出提醒","預算警告","帳務換日時間","資產校正","收支分類","分類規則","指令別名" -> SettingForm(vm,requireNotNull(vm.book))
                    "Android 設定" -> AndroidPanel(vm) { if(android.os.Build.VERSION.SDK_INT>=33) permission.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
                    "隱私" -> PrivacyPanel(vm)
                    "Google Drive" -> DrivePanel(vm)
                    "自動備份" -> VaultPanel(vm)
                    "系統設定" -> PreferencesPanel(vm)
                    "匯出報表" -> {
                        val report=remember(vm.book,vm.reportCommand,vm.day) {
                            requireNotNull(vm.book).report(vm.reportCommand,vm.day)
                        }
                        // 報表頭與按鈕字串只在指令、日期或格式變動時重建。
                        val header=remember(vm.reportCommand,report) { vm.reportCommand+" · "+report.rows.size+" 筆明細" }
                        Label(header)
                        Label("報表包含未加密的分類、金額及備註。請選擇可信任的儲存位置。",coral,14)
                        Row { reportButtons.forEach { (f,upper) ->
                            TextButton(onClick={vm.reportFormat=f}) { Text(upper) }
                        } }
                        val exportLabel=remember(vm.reportFormat) { "Export "+vm.reportFormat.uppercase() }
                        Button(enabled=!vm.busy,onClick={saveReport.launch("cash-"+vm.day+"."+vm.reportFormat)}) {
                            Text(exportLabel)
                        }
                    }
                    "財務確認" -> {
                        Label(vm.askText)
                        Button(enabled=!vm.busy,onClick={
                            if(vm.askText.startsWith("確認排程") && android.os.Build.VERSION.SDK_INT>=33)
                                permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                            vm.accept()
                        }) { Text("Confirm") }
                    }
                    "快捷列","確認刪除多筆","批次記帳","指令歷史" -> CommandPanel(vm)
                    "新增交易","編輯交易" -> Editor(vm,vm.draft!!)
                    "超過單筆支出門檻" -> {
                        Label(vm.draft!!.line(),coral)
                        Button(onClick={vm.save(vm.draft!!,true)},enabled=!vm.busy) { Text("確認入帳") }
                    }
                    "每月預算" -> {
                        var value by remember { mutableStateOf(vm.book!!.budget(vm.day)?.toString().orEmpty()) }
                        Field("每月預算",value,true) { value=it }
                        Button(onClick={vm.budget(value.toLong())},enabled=!vm.busy && (value.toLongOrNull()?:0)>0) { Text("立即套用") }
                        Button(onClick={vm.budget(value.toLong(),true)},enabled=!vm.busy && (value.toLongOrNull()?:0)>0) { Text("下月生效") }
                        TextButton(onClick={vm.budget(null)},enabled=!vm.busy) { Text("停用預算") }
                        Rule()
                        BudgetPlan(vm,requireNotNull(vm.book))
                    }
                    "本地備份","還原備份" -> {
                        if(vm.book!=null) TextButton(onClick={vm.panel="自動備份"}) { Text("自動備份與版本") }
                        TextButton(onClick={vm.panel="Google Drive"}) { Text("Google Drive 備份與還原") }
                        val export = vm.panel=="本地備份"
                        TextButton(onClick={encrypted=!encrypted}) { Text(if(encrypted) encryptOnLabel else encryptOffLabel) }
                        if(!encrypted) Label("明文 JSON 會公開全部帳目，請只使用可信任的位置與檔案。",coral)
                        else {
                        // 說明與儲存按鈕標籤只在備份模式或加密狀態變動時重建。
                        val helpLabel=remember(export) { if(export) "加密保存帳本、交易與預算。請妥善保管密碼，遺失後無法還原。" else "請輸入備份密碼，選擇 .ledger 檔案後會先顯示預覽。" }
                        Label(helpLabel,muted,14)
                        Field("備份密碼（至少 8 字元）",password,secret=true) { password=it }
                        if(export) Field("再次輸入密碼",repeat,secret=true) { repeat=it }
                        }
                        val saveLabel=remember(export,encrypted) { if(!export) "選擇備份檔" else if(encrypted) "儲存加密備份" else "確認儲存明文" }
                        Button(enabled=!vm.busy && (!encrypted || password.length>=8 && (!export || password==repeat)),
                            onClick={ if(export) create.launch("cash-"+vm.day+if(encrypted) ".ledger" else ".json") else pick.launch(arrayOf("*/*")) }) {
                            Text(saveLabel)
                        }
                    }
                    "確認覆蓋" -> {
                        val snapshot = vm.restore!!
                        // 快照摘要與投資組合字串只在快照或帳本變動時重建；密碼欄按鍵不再重新格式化。
                        val snapInfo=remember(snapshot) { "備份共 ${snapshot.entries.size} 筆 · 帳本餘額 $"+snapshot.assets.money() }
                        val portfolioInfo=remember(snapshot) { if(snapshot.finance.valuations.isNotEmpty()) snapshot.finance.portfolio().summary(snapshot.assets) else null }
                        val overrideInfo=remember(vm.book) { "將覆蓋目前 ${vm.book?.entries?.size ?: 0} 筆交易及設定，並清除復原紀錄。請先自行備份，覆蓋後無法復原。" }
                        Label(snapInfo)
                        portfolioInfo?.let { Label(it,muted,13) }
                        Label(overrideInfo,coral)
                        var snapshotOn by remember { mutableStateOf(false) }
                        var key by remember { mutableStateOf("") }
                        var again by remember { mutableStateOf("") }
                        if(vm.book!=null) TextButton(onClick={snapshotOn=!snapshotOn}) { Text(if(snapshotOn) snapshotOnLabel else snapshotOffLabel) }
                        if(snapshotOn) {
                            Label("將取代上次快照，可從設定的本機自動備份開啟。",muted,13)
                            Field("快照密碼（至少 8 字元）",key,secret=true){key=it}
                            Field("再次輸入",again,secret=true){again=it}
                        }
                        val safety=if(snapshotOn) key else null
                        val valid=!snapshotOn || key.length>=8 && key==again
                        Button(onClick={vm.importBook(safety=safety)},enabled=!vm.busy && valid) { Text("確認覆蓋還原") }
                        MergePanel(vm,snapshot,safety,valid)
                    }
                }
                if(vm.panel!="Google Drive" && vm.error.isNotBlank()) Label(vm.error,coral,13)
            }
        },confirmButton={ TextButton(onClick={close()},enabled=!vm.busy) { Text("Cancel") } })
}

@Composable
fun Editor(vm:CashModel,entry:Entry) {
    var income by remember { mutableStateOf(entry.income) }
    var amount by remember { mutableStateOf(entry.expression) }
    var cat by remember { mutableStateOf(entry.category) }
    var note by remember { mutableStateOf(entry.memo) }
    val orig=remember(entry) { java.time.LocalDateTime.parse(entry.time) }
    var date by remember(entry) { mutableStateOf(java.time.LocalDate.parse(entry.date)) }
    var clock by remember(entry) { mutableStateOf(orig.toLocalTime()) }
    val host=LocalHost.current
    if(vm.panel=="編輯交易") {
        Row {
            TextButton(onClick={
                android.app.DatePickerDialog(host,{ _,y,m,d -> date=java.time.LocalDate.of(y,m+1,d) },
                    date.year,date.monthValue-1,date.dayOfMonth).show()
            }) { Text(date.toString()) }
            TextButton(onClick={
                android.app.TimePickerDialog(host,{ _,h,m -> clock=java.time.LocalTime.of(h,m) },
                    clock.hour,clock.minute,true).show()
            }) { Text(clock.toString().take(5)) }
        }
    }
    Row {
        incomeFlags.forEachIndexed { i,flag ->
            TextButton(onClick={if(income!=flag) { income=flag; cat=vm.book!!.suggest(note,flag) }}) {
                Text((if(income) flagLabelsOn else flagLabelsOff)[i])
            }
        }
    }
    Field("金額或算式",amount) { amount=it.take(128) }
    // 規則與帳本查詢只在備註、收支或帳本變動時重掃；金額按鍵不再全表掃描。
    val unconfirmed=remember(vm.book,note,income) { note.isNotBlank() && vm.book!!.confirmedCategory(note.trim(),income)==null }
    if(unconfirmed) Label("新備註，請確認分類",amber,14)
    Field("分類（可自訂）",cat) { cat=it.take(32) }
    Chips(remember(vm.book,income) { vm.book!!.frequentCategories(income) }) { cat=it }
    Field("備註（選填）",note) { note=it }
    val notes=remember(vm.book,income,cat) { vm.book!!.frequentNotes(income,cat) }
    if(notes.isNotEmpty()) Chips(notes) {
        note=it
        if(cat.isBlank()) cat=vm.book!!.suggest(it,income)
    }
    Button(enabled=!vm.busy && amount.isNotBlank() && cat.isNotBlank(),onClick={
        try {
            vm.error=""
            checkInput(date<=vm.day,"未來交易請使用 sub 預定收支")
            val timestamp=if(date.toString()==entry.time.take(10) && clock==orig.toLocalTime())
                entry.time else date.atTime(clock).toString()
            vm.save(entry.copy(date=date.toString(),time=timestamp,item="",amount=Calculator(amount).amount(),income=income,
                category=cat.trim(),expression=amount,note=note.trim()))
        } catch(e:IllegalArgumentException) { vm.error=e.message.orEmpty() }
    }) { Text("Save") }
    if(vm.panel=="編輯交易") TextButton(onClick={vm.delete(entry)},enabled=!vm.busy) { Label("Delete",coral) }
}

@Composable
fun Chips(names:List<String>,click:(String)->Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        names.forEach { name ->
            Label(name,blue,14,Modifier.clickable { click(name) }.padding(8.dp))
        }
    }
}

package dev.teriri.ledger

import androidx.activity.compose.BackHandler
import androidx.core.net.toUri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private data class SettingLink(val section:String,val title:String,val value:String,val key:String,val target:String)
// 版本標籤只建一次；hub 重組不再串接。
private val versionLabel="cash.sh  v"+BuildConfig.VERSION_NAME+" · TWD"
// 規則／別名面板的移除切換與提交按鈕標籤只建一次。
private val removingLabels=listOf("改為新增或更新","改為移除")
private val saveLabels=listOf("Save","Remove")
// 收支切換與欄位標題只建一次；數值欄按鍵不再串接。
private val incomeChips=listOf(listOf("● 支出","收入"),listOf("支出","● 收入"))
private val ruleTitleLabels=listOf(listOf("備註","分類"),listOf("分類名稱","替代名稱（留白即新增）"),listOf("別名","展開指令"))

@Composable
fun ColumnScope.SettingsHub(vm:CashModel,b:Book) {
    val f=b.finance
    val p=f.prefs
    val host=LocalHost.current
    val store=host.privacy
    var search by remember { mutableStateOf("") }
    var local by remember { mutableStateOf("讀取中…") }
    var cloud by remember { mutableStateOf("讀取中…") }
    val scroll=rememberScrollState()
    fun leave() { vm.settingsOpen=false; vm.error=""; vm.input="" }
    BackHandler(enabled=vm.panel.isBlank() && !vm.busy) { leave() }
    LaunchedEffect(vm.panel,vm.busy) {
        if(vm.panel.isEmpty() && !vm.busy) {
            runCatching {
                val (enabled,days,keep)=vm.vaultSettings()
                local=if(enabled) "每 $days 天 · 保留 $keep 份 · "+vm.vaultHealth() else "未啟用"
                cloud=vm.driveDb { db ->
                    val cfg=db.cloud()
                    when {
                        cfg.enabled && cfg.failed -> "備份異常 · "+cfg.status
                        cfg.enabled -> "每 ${cfg.days} 天 · 保留 ${cfg.keep} 份"
                        cfg.account.isEmpty() -> "尚未連結"
                        else -> "已連結 · 自動備份關閉"
                    }
                }
            }.onFailure { local="請開啟查看"; cloud="請開啟查看" }
        }
    }
    // 主題反查只在調色盤變動時重掃；鎖定方式與換日時間來自非反應式 SharedPreferences，
    // 保持每次重組直接讀取以確保最新。
    val theme=remember(p.palette) { themes.entries.firstOrNull { it.value==p.palette }?.key ?: "自訂" }
    val lock=when(store.getString("mode","off")) { "pin" -> "PIN"; "device" -> "裝置驗證"; else -> "未鎖定" }
    val daily=store.getString("daily","").orEmpty().ifBlank { "關閉" }
    val assets by remember(b) { derivedStateOf { b.assets.money() } }
    // 連結表只在帳本、日期、快捷列、備份狀態、頁面或安全設定變動時重建；
    // 搜尋欄按鍵不再每次重組配置 25 個 SettingLink 與串接字串。
    val links=remember(b,vm.day,vm.shortcuts,local,cloud,lock,daily,assets,vm.panel) {
        listOf(
        SettingLink("介面與操作","外觀與字體","$theme · ${p.font} sp · 週${"一二三四五六日"[p.week-1]}起算","config","系統設定"),
        SettingLink("介面與操作","鍵盤、縮放與記帳回饋","快捷備註 ${p.quick} 個 · 字重、間距、配色","font","系統設定"),
        SettingLink("介面與操作","快捷列與按鍵順序","${vm.shortcuts.size} 個按鍵 · ${p.rows} 列","keys","快捷列"),
        SettingLink("帳本與預算","每月預算",(b.budget(vm.day)?.money() ?: "未啟用")+" · 分類預算與儲蓄目標","budget","每月預算"),
        SettingLink("帳本與預算","預算警告",f.thresholds.joinToString(" / ") { "$it%" },"warn","預算警告"),
        SettingLink("帳本與預算","單筆支出提醒",b.settings.limit.money(),"limit","單筆支出提醒"),
        SettingLink("帳本與預算","帳務換日時間",f.cutoff,"cutoff","帳務換日時間"),
        SettingLink("帳本與預算","投資與負債","手動更新市值、未償餘額與淨資產","asset","投資與負債"),
        SettingLink("帳本與預算","資產校正","帳本餘額 "+assets,"asset set","資產校正"),
        SettingLink("帳本與預算","定期與預定收支","${f.plans.count { !it.cancelled }} 個項目","sub","定期與預定收支"),
        SettingLink("分類與指令","收支分類","新增、改名或合併分類","cat","收支分類"),
        SettingLink("分類與指令","常用分類與備註","排序、顏色、釘選與隱藏","pin","常用分類與備註"),
        SettingLink("分類與指令","分類規則","${b.rules.size} 條規則","rule","分類規則"),
        SettingLink("分類與指令","指令別名","${b.aliases.size} 個別名","alias","指令別名"),
        SettingLink("分類與指令","指令歷史","查詢或清除歷史","history","管理歷史"),
        SettingLink("系統與安全","通知、小工具與快速記帳","每日提醒 · $daily","android","Android 設定"),
        SettingLink("系統與安全","安全鎖與畫面隱私","$lock · 截圖、多工預覽","privacy","隱私"),
        SettingLink("備份與資料","帳本檢查","檢查交易、退款及排程關聯","audit","帳本檢查"),
        SettingLink("備份與資料","本機自動備份","$local · 外部資料夾","auto","自動備份"),
        SettingLink("備份與資料","Google Drive",cloud,"drive","Google Drive"),
        SettingLink("備份與資料","手動備份","加密檔案或明文 JSON","backup","本地備份"),
        SettingLink("備份與資料","還原備份","預覽、合併或覆蓋","restore","還原備份"),
        SettingLink("備份與資料","報表匯出","CSV / XLSX / TXT","export","匯出報表"),
        SettingLink("其他","查看最新版本","目前 v"+BuildConfig.VERSION_NAME+" · 開啟 GitHub Releases","version","GitHub"),
        SettingLink("其他","重設外觀與偏好","保留帳目及分類","reset","重設偏好")
        )
    }
    Row(verticalAlignment=Alignment.CenterVertically) {
        Label("❯ 設定總覽",mint,19,Modifier.weight(1f))
        TextButton(onClick=::leave,enabled=!vm.busy){ Text("Back") }
    }
    if(vm.error.isNotBlank() && vm.panel.isBlank()) Label(vm.error,coral,13)
    Field("搜尋設定或指令",search) { search=it }
    LaunchedEffect(search) { scroll.scrollTo(0) }
    // 過濾與分組只在連結表或搜尋字變動時重算，不再每次按鍵重跑 filter＋groupBy。
    // 搜尋比對不再每連結配置五元素清單，逐欄短路比較。
    val filtered=remember(links,search) {
        val s=search.trim()
        links.filter { it.title.contains(s,true) || it.section.contains(s,true) || it.value.contains(s,true) || it.key.contains(s,true) || it.target.contains(s,true) }
    }
    val grouped=remember(filtered) { filtered.groupBy { it.section } }
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)) {
        if(filtered.isEmpty()) Label("沒有符合的設定",muted)
        grouped.forEach { (section,rows) ->
            Label("── $section",blue,13,Modifier.padding(top=14.dp,bottom=4.dp))
            rows.forEach { link ->
                Row(Modifier.fillMaxWidth().clickable(enabled=!vm.busy) {
                    vm.error=""
                    when(link.target) {
                        "GitHub" -> runCatching {
                            host.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                                "https://github.com/teri16/cash.sh/releases/latest".toUri()))
                        }.onFailure { vm.error="無法開啟瀏覽器" }
                        "帳本檢查" -> vm.audit()
                        "重設偏好" -> vm.submit("config reset")
                        "匯出報表" -> { vm.reportFormat="csv"; vm.panel="匯出報表" }
                        else -> vm.panel=link.target
                    }
                }.padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Label(link.title)
                        Label(link.value,muted,13)
                    }
                    Label(link.key+" ›",mint,13)
                }
            }
        }
        Rule()
        Label(versionLabel,muted,13)
    }
}

@Composable
fun SettingForm(vm:CashModel,b:Book) {
    val f=b.finance
    var value by remember(vm.panel) { mutableStateOf(when(vm.panel) {
        "單筆支出提醒" -> b.settings.limit.toString()
        "預算警告" -> f.thresholds.joinToString(" ")
        "帳務換日時間" -> f.cutoff
        else -> ""
    }) }
    var second by remember(vm.panel) { mutableStateOf("") }
    var income by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    fun apply(cmd:String) {
        vm.error=""
        vm.submit(cmd)
    }
    fun save(cmd:String,valid:Boolean=true) {
        if(valid) apply(cmd) else vm.error="請檢查輸入格式"
    }
    when(vm.panel) {
        "管理歷史" -> {
            TextButton(onClick={vm.input=""; vm.panel="指令歷史"}) { Text("搜尋指令歷史") }
            TextButton(onClick={vm.ask("清除指令歷史","帳目與復原紀錄會保留") {
                vm.submit("history clear"); vm.panel=""
            }}) { Text("清除指令歷史",color=coral) }
            return
        }
        "單筆支出提醒" -> Field("超過多少元時提醒",value,true){value=it}
        "預算警告" -> Field("警告百分比，以空格分隔",value){value=it}
        "帳務換日時間" -> Field("每日換日時間 HH:mm",value){value=it}
        "資產校正" -> {
            // 餘額字串只在帳本變動時重建；校正欄按鍵不再重新格式化。
            val assetLine=remember(b) { "帳本餘額 "+b.assets.money()+" · 不含投資與負債" }
            Label(assetLine)
            Field("校正後帳本餘額",value,true){value=it}
            Field("原因（選填）",second){second=it}
        }
        "收支分類","分類規則","指令別名" -> {
            val category=vm.panel=="收支分類"
            val alias=vm.panel=="指令別名"
            // 收支切換按鈕與規則／別名條目只在相關狀態變動時重建；
            // 數值欄按鍵不再重新配置清單、過濾或排序。
            if(!alias) Chips(incomeChips[if(income) 1 else 0]) { income=it.endsWith("收入") }
            val prefix=if(income) "+" else "-"
            if(category) Chips(remember(b,income) { b.categories(income) }) { value=it }
            else {
                val (entries,sortedKeys)=remember(b,alias,income) {
                    val e=if(alias) b.aliases else b.rules.filterKeys { it.startsWith(prefix) }.mapKeys { it.key.drop(1) }
                    e to e.keys.sorted()
                }
                Chips(sortedKeys) { value=it; second=entries[it].orEmpty() }
                TextButton(onClick={removing=!removing}) { Text(removingLabels[if(removing) 1 else 0]) }
            }
            val mode=when { category -> 1; alias -> 2; else -> 0 }
            Field(ruleTitleLabels[mode][0],value){value=it}
            if(!removing) Field(ruleTitleLabels[mode][1],second){second=it}
        }
    }
    Button(enabled=!vm.busy && value.isNotBlank(),onClick={
        val v=value.trim()
        val other=second.trim()
        val sign=if(income) "+" else "-"
        val single=v.none { it.isWhitespace() } && !v.startsWith("+")
        when(vm.panel) {
            "單筆支出提醒" -> apply("limit $v")
            "預算警告" -> save("budget warn $v",v.split(SPACES).all { it.toIntOrNull() in 1..1000 })
            "帳務換日時間" -> save("cutoff $v",v.matches(clockInput))
            "資產校正" -> apply("asset set $v $other")
            "收支分類" -> save(if(other.isBlank()) "cat add $sign $v" else "cat mv $sign $v $other",single && other.none { it.isWhitespace() })
            "分類規則" -> {
                val item=if(income) "+$v" else v
                save(if(removing) "rule rm $item" else "rule add $item $other",single && (removing || other.isNotEmpty() && other.none { it.isWhitespace() }))
            }
            "指令別名" -> save(if(removing) "unalias $v" else "alias $v $other",single && (removing || other.isNotBlank()))
        }
    }) { Text(saveLabels[if(removing) 1 else 0]) }
}

# 工作紀錄：cash.sh v1.8.4 熱路徑效能優化

日期：2026-12-30　提交：`fbe3e38`　版本：versionCode 33 / versionName 1.8.4

## 目標

消除熱路徑上的重複開銷：每次按鍵、每筆金額渲染、每次開啟加密帳本都會重新建立昂貴物件。本次不改資料模型、不改資料庫 schema，pure performance hardening。

## 變更內容（16 檔，+110 / −53）

### 1. Regex 全部預編譯為頂層常數

每次 `Regex(...)` 呼叫都會重新編譯 pattern。熱路徑（輸入輔助每次按鍵、指令提交、報表查詢）上的正規式全數抽出為常數：

- `Calculator.kt`：`parseEntry` 的 7 個模式（`calcChars`、`dateBody`、`itemAmount`、`trailingAmount`、`trailingAmountStrict`、`numericBody`、`mixedRun`）。
- `Commands.kt`：指令解析 11 個模式（`SPACES`、`aliasName`、`daysAgo`、`weekDayWord`、`lastMonthDay`、`fullDate`、`shortDate`、`optionFlag`、`clockTime`、`dayRange`、`yearMonthSlash`）。
- `PlanCommands.kt`：排程規則解析模式。
- `Reports.kt`：`reportDayRange`、`reportYear` 等統計模式。
- `CashModel.kt`：`historyJump`（`![0-9]+`）。

### 2. 格式化器快取

- `CashModel.kt`：`money()` 改用 `ThreadLocal.withInitial { NumberFormat.getIntegerInstance(Locale.US) }`。`NumberFormat` 非執行緒安全，且每次建立都會載入 locale 資料；現在每執行緒僅建立一次。搭配 `!!` 消除 Kotlin 2.1.20 可空警告。
- `MainActivity.kt`：畫面標題的 `DateTimeFormatter`（`headerDayFormat`、`monthHeaderFormat`）預建為常數，不再每次 recomposition 重建。

### 3. SQLCipher 原生函式庫只載入一次

`Store.kt` 的 `openLedger()` 原本每次呼叫都執行 `System.loadLibrary("sqlcipher")`。新增 `@Volatile private var sqlcipherLoaded` 守衛，於既有 `@Synchronized` 區間內 double-check，確保只載入一次。

## 刻意未動的部分

- **Room 索引**：新增索引需 migration v3→v4 與 schema 導出，超出本次範圍。
- **`DriveApi.storeVerified` 多重驗證**：保留完整校驗，不冒取一致性風險。
- **`Integration.remind()` 全表掃描**：規模尚小，重寫成本大於收益。

## 驗證結果

| 項目 | 結果 |
|---|---|
| 建置 | `assembleDebug` / `assembleRelease` 零警告 |
| 單元測試 | `testDebugUnitTest` 16 檔 91 項全過 |
| 模擬器測試 | 7/7 全過（0 skipped、0 failed） |
| 原地升級 | 1.8.3 建帳本（資產 3,000 / 預算 2,000 / 提醒 500）→ `-r` 覆蓋 1.8.4 →「3,000 preserved」、versionName 1.8.4、無崩潰 |
| 附件完整性 | 遠端 APK 下載回驗，SHA256 與 `SHA256SUMS` 一致：`7af49c8a…cca63197` |

## 過程中排除的兩個問題

1. **`encryptedLifecycle` 失敗**：確認排程時 app 會請求 `POST_NOTIFICATIONS`（`Panels.kt`，v1.2.0 既有行為）。全新安裝的模擬器缺少該權限時，系統權限對話框蓋住 Activity，ComposeTestRule 報「No compose hierarchies found」。解法：測試前 `pm grant dev.teriri.ledger.debug android.permission.POST_NOTIFICATIONS`，之後完整套件 7/7 通過。屬測試環境問題，非 v1.8.4 回歸。
2. **升級腳本座標解析**：PowerShell 解析 uiautomator bounds `[x1,y1][x2,y2]` 時 `-split` / `-replace` 對 `][` 不可靠，改用 `[regex]::Matches($s,'\d+')` 抽取 4 個數字。

## 發布流程

1. 版本號：`app/build.gradle.kts` → `versionCode = 33`、`versionName = "1.8.4"`。
2. 提交：`fbe3e38`「Precompile regex patterns and cache formatters in hot paths in v1.8.4」，git tag `v1.8.4`，推送至 `origin/main`（remote 歷史曾被改寫，已 rebase 後 fast-forward）。
3. 簽名 Release APK：`assembleRelease`（env `CASH_KEYSTORE` 等），產物與 `SHA256SUMS`、`release-notes.md` 存於 `$HOME\cash-sh-tools\release-v1.8.4\`。
4. GitHub Release：<https://github.com/teri16/cash.sh/releases/tag/v1.8.4>，標題「cash.sh v1.8.4｜熱路徑效能優化」，附件 `cash.sh-1.8.4.apk` + `SHA256SUMS`。notes 本體確認 UTF-8 正確。

## 發布後追加：快捷鍵放大（同日，發布為 v1.8.5）

`Shortcuts.kt` 的共用 `Key` composable 放大：字級 14sp → 16sp、clickable padding 由 9×10dp 增至 12×13dp。因快捷列按鍵、輸入時的運算鍵（`+ - × ÷ ( ) @ // ;` 與 `Tab + - @ / ~ = ;`）、↑/↓ 導覽鍵與輸入建議鍵全部共用同一 `Key`，單點修改即兩類同步放大；字級仍受 `prefs.font` 設定縮放，觸控目標也更大。此變更以 versionCode 34 / versionName 1.8.5 發布（commit `687e94d`、tag `v1.8.5`），91 項單元測試、7 項模擬器測試通過，已驗證從 v1.8.4 原地升級。

## 發布後追加二：移除運算子快捷列、主輸入欄預設數字鍵盤（同日）

- `Shortcuts.kt`：刪除輸入非空白時快捷列變成運算子鍵（`+ - × ÷ ( ) @ // ;` 與 `Tab + - @ / ~ = ;`、Clear）的分支，一併移除未使用的 `append`；輸入時該列留空，僅保留 ↑/↓ 導覽鍵。
- `MainActivity.kt`：主輸入欄 `BasicTextField` 的 `keyboardOptions` 加上 `keyboardType=KeyboardType.Number`，開啟鍵盤預設為數字符號鍵盤，不再跳出注音或英文鍵盤。
- 此變更以 versionCode 35 / versionName 1.8.6 發布（commit `56b0838`、tag `v1.8.6`），91 項單元測試、7 項模擬器測試通過，已驗證從 v1.8.5 原地升級。

## 發布後追加三：背景輪詢、備份驗證與熱路徑重掃描（同日，發布為 v1.8.7）

- `CashModel.kt`：移除 no-op `refresh()` 與 `init` 內 15 秒輪詢迴圈（迴圈體只呼叫空的 `refresh`，換日更新已由 `scheduleCheck` 與前景 recomposition 覆蓋）；啟動的 `db.load()?.validate()` 改為 `db.load()`——所有寫入路徑（`Store.replace/modify/batch`、`Finance.due`、`Ledger` 改名合併等）均已全量驗證，冷啟動不再多跑一次 O(n) 掃描。
- `MainActivity.kt`：移除僅呼叫空 `refresh()` 的 `onResume` 與 `LaunchedEffect(Unit)`。
- `Integration.kt`：`remind()` 的 `createNotificationChannel` 改為每行程僅註冊一次（`@Volatile noticeChannels`），通道名稱固定為「每日提醒」／「快速記帳」（通道建立後不可變，原實現在每次通知都重傳標題）；`AndroidPanel` 儲存鈕移除 `vm.refresh()`。
- `Panels.kt`：「匯出報表」面板的 `report()` 以 `remember(vm.book,vm.reportCommand,vm.day)` 包裹，recomposition 不再重算報表。
- `SettingsHub.kt`：`b.assets` fold 以 `remember(b) { derivedStateOf { … } }` 包裹，資產餘額僅在帳本變動時重算。
- `Store.kt`：`Backup.export` 拆為 `encrypt`（回傳密封字節＋推導金鑰）與 wrapper；新增 `read(bytes,key,validate)` 多載與共用 `decode()`；密碼版 `read` 增加 `validate` 參數（預設 true，原語意不變）。
- `Vault.kt`（`createSnapshot`、`beforeRestore`）與 `DriveApi.kt`（`storeVerified`）：round-trip 驗證重用已推導的 PBKDF2 金鑰（600k 迭代）並跳過冗餘 `validate()`——`encrypt` 已驗證過，每次備份省下一次金鑰推導與一次全帳本掃描。
- `CashModel.kt` `save()`：重複偵測掃描利用 `entries` 的時間排序，日期越過目標日即 `break`，從全歷史掃描縮為僅同日期筆數。
- 此變更以 versionCode 36 / versionName 1.8.7 發布（commit `5ed4209`、tag `v1.8.7`），91 項單元測試、7 項模擬器測試通過，已驗證從 v1.8.6 原地升級（3,000 preserved、versionName=1.8.7、無崩潰）。

## 發布後追加四：寫入驗證增量與每指令捷徑（同日，發布為 v1.8.8）

- `Ledger.kt`：`Book.validate()` 新增 `fresh:Set<String>?` 參數（預設 null＝全量驗證，語意不變）；指定時僅對本次寫入的交易執行 UUID／時間解析與格式檢查，重複 id 索引、排程鍵、退款關聯與資產餘額等全列表不變量照常執行。
- `Store.kt`：`applyRows` 只驗證 `after+refunds` 的 id；`changeFinance` 在 entries 未變時以空集合跳過逐筆格式檢查、僅驗證 settle 新附加的尾端交易。所有落盤路徑（`replace`、`merge`、`moveCategory`）仍為全量驗證。
- `Integration.kt`：`remind()` 先讀取 `pinNotice` 與 `daily`，未設定任何提醒時直接返回——每筆指令不再呼叫 `areNotificationsEnabled()` binder；`pinNotice` 改讀一次共用。
- `Shortcuts.kt`：批次記帳面板的 `datedEntry` 解析與 `frequentCategories` 掃描改用 `remember(line,book,vm.day)`／`remember(book,parsed.income)`，recomposition 不再逐筆重算。
- `Finance.kt`：`due()` 的 waiting 鍵改以 `groupBy` 一次分組，取代每個 plan 各自 `startsWith` 掃過全部 waiting 鍵（O(P×W)→O(W)）。
- 此變更以 versionCode 37 / versionName 1.8.8 發布（功能 commit `90fb72e`、bump commit `6f01061`、tag `v1.8.8`），91 項單元測試、7 項模擬器測試通過。

## 發布後追加五：重複檢查的時間戳解析消除（同日，發布為 v1.8.9）

- `Ledger.kt`：`duplicateSources()` 將每列時間字串預解析一次（`times` 清單與 `previousTime`），新增 `internal fun resembles(a,aTime,b,bTime)` 直接比較已解析的 `LocalDateTime`，逐對比較不再各自 `LocalDateTime.parse`；公開 `Entry.resembles(other)` 改 delegate 新函式，語意不變。
- `CashModel.kt`：`save()` 重複檢查的回溯掃描前預解析 `eTime`，目標列只解析一次。
- 「刻意未動的部分」三項結案分析：
  - **Room 索引**：不需要——所有 SQL 路徑走主鍵自動索引或 rowid，日期篩選在記憶體進行，沒有查詢路徑需要新索引。
  - **`Integration.remind()` 全表掃描**：v1.8.8 後未設定提醒時直接返回，每日至多執行一次，重寫收益已達成。
  - **`DriveApi.storeVerified` 多重驗證**：保留完整校驗，不冒一致性風險（原決策不變）。
- 此變更以 versionCode 38 / versionName 1.8.9 發布（功能 commit `5752daa`、bump commit `eecf3ef`、tag `v1.8.9`），91 項單元測試、7 項模擬器測試通過。

## 發布後追加六：主輸入欄改用完整鍵盤（同日，發布為 v1.8.10）

- `MainActivity.kt`：主記帳輸入欄的 `KeyboardType.Number`（純數字鍵盤）改為 `KeyboardType.Text`（完整輸入鍵盤＋數字列），並加 `autoCorrect=false` 避免 IME 自動修正干擾金額、算式與指令；中文輸入與數字列皆保留，`ImeAction.Send` 送出行為不變。
- 編輯面板的金額欄本來即用 `KeyboardType.Text`，不受影響；預算、PIN、備份間隔等純數字設定欄仍維持 `KeyboardType.Number`。
- 驗證：`dumpsys input_method` 確認主輸入欄 editor 為 `inputType=0x1`（TYPE_CLASS_TEXT）、`noAutoCorrect`、imeOptions 含 IME_ACTION_SEND。
- 此變更以 versionCode 39 / versionName 1.8.10 發布（功能 commit `386841f`、bump commit `4aac4ab`、tag `v1.8.10`），91 項單元測試、7 項模擬器測試通過，v1.8.9 原地升級資產 3,000 保留。

## 發布後追加七：重複掃描與重複解析消除（同日，發布為 v1.8.11）

- `Ledger.kt`：`validate()` 單遍化——重複索引（`indexed`）、排程鍵收集（`scheduled`）、退款分組（`refunds`）與餘額累加合併為同一趟 entries 掃描，取代原本額外的 `mapNotNull { it.scheduleKey }`、`filter { it.refundOf != null }.groupBy` 與 `assets` 摺疊；餘額改用 `finance.corrections` 的 `fold` 加 `Math.addExact` 直接累加 `e.delta`，不再走 `assets` 屬性。
- `Finance.kt`：`replacePlan` 的 carryover 抽取——下次扣款日、目前期間地板與提前跳過款項 carryover 的三組重複 `when(draft.unit)` 週期計算，抽成共用的 `periodStart(unit,day,week)`／`periodEnd(unit,start)`；語意等價（月／年／週／日四種週期的起訖一致）。
- `SettingsHub.kt`：設定頁分類 chips 改用 `remember(b,income) { b.categories(income) }`，recomposition 不再重掃全部 entries、排程與規則。
- `Panels.kt`：編輯面板 `entry.time` 共享解析——`orig = remember(entry) { LocalDateTime.parse(entry.time) }`，Save 按鈕的時間戳比對不再重複 `LocalDateTime.parse`。
- `DriveApi.kt`：版本輪替的建立時間只解析一次——`stamped = files.map { it to Instant.parse(it.created) }`，filter 與 sort 共用同一份時間戳，不再對同一字串重複 parse。
- 此變更以 versionCode 40 / versionName 1.8.11 發布（功能 commit `9e5ddc2`、bump commit `8a69083`、tag `v1.8.11`），91 項單元測試、7 項模擬器測試通過，v1.8.10 原地升級資產 3,000 保留。

## 發布後追加八：排程日期快取與入帳插入、報表掃描合併（同日，發布為 v1.8.12）

- `Finance.kt`：`Schedule` 的 `start`／`end`／`resumeOn` 改為 `lazy` 解析（`startDay`／`endDay`／`resumeDay`），`validate()` 與 `dates()` 共用同一份結果；`outstanding()` 與 `settle()` 的 `minOfOrNull { LocalDate.parse(it.start) }` 改用 `startDay`，每次呼叫不再對所有排程重新 parse。
- `Ledger.kt`：`categories()` 與 `frequentCategories()` 共用新的 `categoryCounts(income)` 單遍計算——出現順序的分類清單與每類計數一次完成，設定頁與輸入提示不再各自 `filter+groupBy` 全表掃描。
- `Store.kt`：`writeRows()` 一般路徑以二分插入取代全表 `sortWith`（過濾後的清單仍有序，新增的少數幾筆以 `binarySearch` 插入）；`modify()` 的分類變更偵測與退款搬移共用同一份 `beforeById` 索引，兩個 O(n×m) 的 `any { old.id==it.id }` 巢狀掃描降為 O(n)。
- `Reports.kt`：`stat asset` mode 的三次 entries 掃描（期初前總和、區間內總和、校正過濾）合併為兩趟線性迴圈——帳本與校正各掃一遍，依時間排序單遍分出期初與區間增減。
- `Finance.kt`＋`BudgetPlan.kt`：`alerts()` 不再分別呼叫 `summary()`＋`reserved()`＋`budgetView()`（最多三趟全表掃描），改用單次 `budgetView(day)`；`BudgetView` 新增 `spent` 欄位，`spent+reserved` 即原 `summary.expense+reserved`，語意等價。
- `SchedulePanel.kt`：總覽列的 `list.count { it.date<=vm.day }` 與 `b.reserved(vm.day)` 各自只計算一次，remember 區塊內的重複呼叫消除。
- 此變更以 versionCode 41 / versionName 1.8.12 發布（功能 commit `edcdfb5`、bump commit `d328a4c`、tag `v1.8.12`），91 項單元測試、7 項模擬器測試通過，v1.8.11 原地升級驗證資產保留。

## 發布後追加九（預算與列尾 memoize、週期選項常數化、單遍收集，對應 v1.8.13）。

- `MainActivity.kt`：Ledger 重組時 compact 與一般分支兩處 `book.budget(vm.day)` 合併為單一 `remember(book,vm.day)`；列尾 `rows.sumOf { it.delta }` 改為 `remember(rows)`，清單頁尾不再每次重組全表加總。
- `BudgetPlan.kt`：分類上限清單 `sortedBy` 改為 `remember(f.categoryCaps,state)`，僅當上限或用量變動時重排。
- `SchedulePanel.kt`：週期選項提升為頂層 `cycleValues`／`cycleKeys` 常數；`PlanForm` 不再每次重組複製 `cycles.values.toList()`，點擊反查由 O(n) 降為 O(1)。
- `Scheduler.kt`：無消費標記日期以 `hashSetOf` 單遍收集，取代 `filter+map+toSet` 三趟遍歷。
- `Finance.kt`：`refund()` 退款上限以 `sumOf { if(...) }` 單遍累加，消除 `filter+sumOf` 兩趟掃描。
- `Reports.kt`：年視圖每月收入／支出單遍累加，取代 `sumOf(netIncome)+sumOf(netExpense)` 兩趟。
- `DeviceTest.kt`：新增 `@Before` 以 UiAutomation shell 預授 `POST_NOTIFICATIONS`。乾淨安裝會重置 runtime 權限，原本點「確認排程」的 Confirm 會彈出系統授權框蓋住 Activity，與 `waitText` 輪詢形成競態（模擬器上重現 2/2 失敗）；預授後授權框不再出現，測試穩定。
- 此變更以 versionCode 42 / versionName 1.8.13 發布（功能 commit `cf17b1f`、bump commit `9970c85`、測試 commit `cc2b3c2`、tag `v1.8.13`），91 項單元測試、7 項模擬器測試通過，v1.8.12 原地升級驗證資產保留。

## 發布後追加十（stat 單遍彙總、Due key 快取、waiting 單遍掃描，對應 v1.8.14）。

- `Reports.kt`：stat 摘要的收入、支出、定期支出與非零支出清單以單遍迴圈同時累加，取代 `sumOf`＋`filter` 四趟遍歷；compare 模式的前期收入、支出與分類差額亦單遍累加，取代三趟。
- `Finance.kt`：`Due.key` 由計算屬性改為建構時串接，`due()` 過濾、`outstanding()` 與結算路徑重複讀取 `it.key` 不再每次重新組字串。
- `Finance.kt`：`reservedByCategory` 的 `first.toString()` 提出迴圈，waiting 掃描改單遍 for-loop，取代 filter＋forEach 兩段。
- `Finance.kt`：`budget()` 的 `YearMonth.from(day).toString()` 提出 filter lambda，月份字串不再逐 key 重複串接。
- `Portfolio.kt`：投資市值與未償負債單遍累加，取代兩趟 `sumOf`。
- 此變更以 versionCode 43 / versionName 1.8.14 發布（功能 commit `d02832a`、bump commit `8584280`、tag `v1.8.14`），91 項單元測試、7 項模擬器測試通過，v1.8.13 原地升級驗證資產保留。

## 發布後追加十一（結算 noSpend 單遍、排程摘要單遍、報表聚合單遍、手勢短路，對應 v1.8.15）。

- `Finance.kt`：`post()` 結算以單遍迴圈收集非定期支出日期，並改以 `hashSetOf` 相減；原本 `Set - List` 的 `removeAll` 對 List 逐筆 contains 是 O(n×m)，雜湊集合後降為線性。
- `SchedulePanel.kt`：本月已扣金額單遍累加，取代 `filter+sumOf`；待定金額與浮動筆數單遍同時累加，取代 `sumOf+count` 兩趟。
- `Reports.kt`：支出分類／備註明細聚合改單遍 `linkedMapOf` 累加，取代 `groupBy+mapValues` 兩趟（鍵順序不變）。
- `Store.kt`：批次備註學習規則改單遍迴圈寫入，取代 `filter+forEach` 兩趟。
- `MainActivity.kt`：縮放手勢雙指計數找到 2 指即短路，指針事件不再全掃 changes。
- 此變更以 versionCode 44 / versionName 1.8.15 發布（功能 commit `1c7de54`、bump commit `7441dfb`、tag `v1.8.15`），91 項單元測試、7 項模擬器測試通過，v1.8.14 原地升級驗證資產保留。

## 發布後追加十二（BudgetPlan 預算 memoize、noSpend hoist、年視圖單遍、replacePlan 前綴 hoist，對應 v1.8.16）。

- `BudgetPlan.kt`：`book.budget(vm.day)` 改為 `remember(book,vm.day)`，重組時不再掃描預算表鍵（與 v1.8.13 主畫面修複同型）。
- `MainActivity.kt`：無消費標記檢查 hoist 為 `remember(book,vm.day)`，不再每次重組串接日期字串。
- `Reports.kt`：年視圖每月收入與支出單遍 `LongArray` 累加，取代 `groupBy` 的每月中間清單配置。
- `Finance.kt`：`replacePlan` 的排程 id 前綴提出迴圈（原本逐 key 重複串接 `id+"@"`），`handled` 掃描單遍收集已處理日期，carryover 迴圈改單遍 for。
- 此變更以 versionCode 45 / versionName 1.8.16 發布（功能 commit `66fd85e`、bump commit `c9b19ca`、tag `v1.8.16`），91 項單元測試、7 項模擬器測試通過，v1.8.15 原地升級驗證資產保留。

## 發布後追加十三（MergePanel 估值比對 memoize、報表分頁快取、排程 memo lazy、趨勢單遍，對應 v1.8.17）。

- `Vault.kt`：合併預覽面板的估值新增與衝突比對改 `remember(remote,local)`，開關切換不再重複掃描估值清單。
- `Panels.kt`：完整報表分頁字串 `chunked(40)+joinToString` 改 `remember(lines)`，面板重組不再重複切頁。
- `Finance.kt`：`Schedule.memo` 由每次存取重建清單並 filter＋distinct＋join，改為 `by lazy`，同一排程實體只算一次。
- `Reports.kt`：`stat trend` 趨勢桶累加改單遍 `linkedMapOf`，取代 `groupBy+mapValues` 兩趟與每桶清單配置。
- 此變更以 versionCode 46 / versionName 1.8.17 發布（功能 commit `e3a5cf3`、bump commit `cd79041`、tag `v1.8.17`），91 項單元測試、7 項模擬器測試通過，v1.8.16 原地升級驗證資產保留。

## 發布後追加十四（suggest 單遍掃描、due 字串範圍先行過濾、reservedByCategory 單次 indexOf，對應 v1.8.18）。

- `Ledger.kt`：`suggest` 分類推測改單遍反向掃描，同時收集第一個確切與第一個部分比對（原本兩趟走訪序列）；規則比對改手動掃描取最長鍵，不再配置 `filter` 中間清單。
- `Finance.kt`：`due()` 的待處理鍵先以 ISO 日期字串範圍過濾再 `LocalDate.parse`（字典序即時間序），避免解析範圍外日期。
- `Finance.kt`：`reservedByCategory` 的待處理鍵改單次 `indexOf('@')` 掃描，取代 `substringAfter`＋`substringBefore` 兩趟走訪。
- 此變更以 versionCode 47 / versionName 1.8.18 發布（功能 commit `1e1a96b`、bump commit `2c81c57`、tag `v1.8.18`），91 項單元測試、7 項模擬器測試通過，v1.8.17 原地升級驗證資產保留。

## 發布後追加十五（排程面板篩選排序 memoize、統計模式表 hoist、報表行清單與行尾空白快取，對應 v1.8.19）。

- `SchedulePanel.kt`：排程清單的篩選與排序改 `remember(b.finance.plans,open,filter,vm.day)`，列內 Field 金額輸入引發的重組不再重新過濾＋排序全部排程；篩選項清單 hoist 為常數 `panelFilters`。
- `SchedulePanel.kt`：StatPanel 的模式表與兩組 Chips 按鍵 hoist 為常數 `statModes`／`statFirstKeys`／`statRestKeys`；報表比較前綴與內文清單改 `remember(lines,view)`，重組不再重複 slice＋drop＋map。
- `SchedulePanel.kt`：RecurringOverview 的行尾空白摺入 `remember(b,vm.day)` 區塊，重組不再逐行重新串接。
- 此變更以 versionCode 48 / versionName 1.8.19 發布（功能 commit `e0b90a5`、bump commit `0958f36`、tag `v1.8.19`），91 項單元測試、7 項模擬器測試通過，v1.8.18 原地升級驗證資產保留。

## 發布後追加十六（輸入列智慧輔助每按鍵配置優化，對應 v1.8.20）。

- `TerminalAssist.kt`：`assist()` 在別名表空白時直接重用常數 `completions`，不再每次按鍵配置合併清單並 `distinct`。
- `TerminalAssist.kt`：建議清單改單趟走訪、湊滿 8 個即停，取代 `filter→take→map` 的三份中間清單。
- `TerminalAssist.kt`：拼字相近提示的 `verb.lowercase()` 提出迴圈外，不再每個選項重新配置字串。
- 此變更以 versionCode 49 / versionName 1.8.20 發布（功能 commit `e494a50`、bump commit `8957791`、tag `v1.8.20`），91 項單元測試、7 項模擬器測試通過，v1.8.19 原地升級驗證資產保留。

## 發布後追加十七（mono TextStyle 快取與頭部字串 memoize，對應 v1.8.21）。

- `Preferences.kt`：`mono` 由每次存取重建 `TextStyle`（含 `listOf(...)` 字體面配置）改為 `remember(prefs,colors)` 快取，字體面清單 hoist 為常數 `faces`；`Label()` 與每列交易取用不再重建。
- `MainActivity.kt`：今日支出字樣與樣式、compact 分支兩行、概覽日期、摘要 AnnotatedString、列數合計字串均改 `remember`，按鍵重組不再重新串接＋格式化。
- `Shortcuts.kt`：快捷列分組改 `remember(vm.shortcuts,rows)`，不再每次按鍵重組重新 `chunked`。
- 此變更以 versionCode 50 / versionName 1.8.21 發布（功能 commit `d50b94b`、bump commit `e47a2ab`、tag `v1.8.21`），91 項單元測試、7 項模擬器測試通過，v1.8.20 原地升級驗證資產保留。

## 發布後追加十八（TransactionLine 快取與 frequentNotes prefix 單次串接，對應 v1.8.22）。

- `MainActivity.kt`：`TransactionLine` 的金額字串與樣式改 `remember(e)` 快取，`amount.length` 只計算一次；每列交易重組不再重新格式化＋配置樣式。
- `Ledger.kt`：`frequentNotes` 每筆備註只串接一次 prefix，排序比較不再於每次比較時重新串接字串（原為 O(n log n) 次字串配置）。
- `Panels.kt`：`Field` 數字欄改單迴圈收集數字，不再每次按鍵配置 `filter` 中間清單。
- 此變更以 versionCode 51 / versionName 1.8.22 發布（功能 commit `bdeed61`、bump commit `4f2a89d`、tag `v1.8.22`），91 項單元測試、7 項模擬器測試通過，v1.8.21 原地升級驗證資產保留。

## 發布後追加十九（SettingsHub 連結表快取與 PortfolioPanel 摘要 remember，對應 v1.8.23）。

- `SettingsHub.kt`：25 個 SettingLink 連結表改 `remember(b,day,shortcuts,local,cloud,lock,daily,assets,panel)` 快取；搜尋過濾與分組改 `remember(links,search)`／`remember(filtered)`，搜尋欄按鍵不再每次重組重建連結表＋filter＋groupBy。
- `Portfolio.kt`：`PortfolioPanel` 淨資產摘要字串與未結清清單改 `remember`，名稱與金額欄按鍵不再觸發重算；分頁與類型列 hoist 為常數。
- `Reports.kt`：`report()` 的模式與開關表 hoist 為頂層常數，不再每次呼叫配置。
- 此變更以 versionCode 52 / versionName 1.8.23 發布（功能 commit `4aba428`、bump commit `85dbfe1`、tag `v1.8.23`），91 項單元測試、7 項模擬器測試通過，v1.8.22 原地升級驗證資產保留。

## 發布後追加二十（常數 hoist 與快捷列面板按鍵解析快取，對應 v1.8.24）。

- `Panels.kt`：Editor 的收入／支出旗標清單與 Setup 的主題清單 hoist 為頂層常數，重組不再配置。
- `SchedulePanel.kt`：篩選列字串改 `remember(filter)`，列內 Field 按鍵不再重新串接；StatPanel 日期選項 hoist 為常數。
- `Shortcuts.kt`：快捷列說明字串 hoist 為常數；快捷列面板的按鍵解析改 `remember(value)`，按鍵不再每次 split＋filter＋distinct。
- `Privacy.kt`：逾時選項清單 hoist 為常數。
- 此變更以 versionCode 53 / versionName 1.8.24 發布（功能 commit `8d27351`、bump commit `a11270e`、tag `v1.8.24`），91 項單元測試、7 項模擬器測試通過，v1.8.23 原地升級驗證資產保留。

## 發布後追加二十一（預算列快取與設定面板清單 hoist，對應 v1.8.25）。

- `MainActivity.kt`：Ledger 預算餘額與進度條字串改 `remember(budgetLimit,summary,reserved)`，輸入欄按鍵重組不再重複 money() 格式化、字串重複與百分比格式化。
- `Preferences.kt`：主題鍵值、字體、每週起始日與成功訊息清單 hoist 為頂層常數；數值列改 `remember`，自訂配色欄按鍵不再重配置六組 Triple。
- `FavoritePanel.kt`：模式與色板選項清單 hoist 為頂層常數，面板重組不再配置。
- 此變更以 versionCode 54 / versionName 1.8.25 發布（功能 commit `0401e84`、bump commit `43e650f`、tag `v1.8.25`），91 項單元測試、7 項模擬器測試通過，v1.8.24 原地升級驗證資產保留。

## 發布後追加二十二（重組熱點與磁碟 I/O 快取批次，對應 v1.9.0）。

- `Panels.kt`：匯出格式與按鈕標籤 hoist 為頂層常數；報表頭、Export 標籤、收支旗標兩態標籤、新備註分類檢查與確認覆蓋快照／投資組合／覆蓋摘要改 `remember`，按鍵重組不再重新串接或全表掃描。
- `Integration.kt`：到期通知標籤清單 hoist 為常數。
- `Vault.kt`：分頁 chips 與合併順序 hoist；VaultPanel 版本清單、日期格式化與還原前快照偵測移入 `LaunchedEffect(vm.busy)`，欄位按鍵重組不再 hit disk 或重建 DateFormat；外部資料夾名稱解析改 `remember(external)`。
- `SchedulePanel.kt`：PlanForm 摘要 Label 改 `remember(auto,price,unit,interval,income)`，chips 改 `remember(auto,income)`。
- `SettingsHub.kt`：版本標籤 hoist；主題反查改 `remember(p.palette)`；搜尋比對改逐欄短路；資產校正餘額字串改 `remember(b)`；收入 chips 與條目／排序鍵改 `remember`。
- `Finance.kt`：預設警告門檻清單 hoist 為頂層常數，構造不再配置。
- `Shortcuts.kt`：預設按鍵字串 hoist；指令歷史列字串改 `remember(hits)`，重組不再逐列重串接。
- `DrivePanel.kt`：雲端狀態與驗證時間字串改 `remember(settings)`；版本列與標籤改 `remember(versions,limit)`，密碼欄按鍵不再重新格式化。
- `Portfolio.kt`：分頁列與標籤字串改 `remember(rows,page)`。
- `BudgetPlan.kt`：摘要字串改 `remember(state,limit,goal)`；分類上限排序與列字串合併為單一 `remember`。
- `MainActivity.kt`：歷史列預先串接顯示字串；TransactionLine 列號、日期與分類字串改 `remember`，縮放或忙碌狀態重組不再重新截串。
- 此變更以 versionCode 55 / versionName 1.9.0 發布（功能 commit `d703adb`、bump commit `0ebc304`、tag `v1.9.0`），91 項單元測試、7 項模擬器測試通過，v1.8.25 原地升級驗證資產保留。

## 發布後追加二十三（合併面板與列快照批次，對應 v1.9.1）。

- `Vault.kt`：MergePanel 摘要、還原切換與確認按鈕兩態標籤改 `remember`；合併採用目標字串 hoist 為常數；估值、分頁與衝突列字串改 `remember`，開關與按鍵重組不再逐列 money()／line() 串接。
- `Shortcuts.kt`：確認刪除多筆的淨額與列字串改 `remember(vm.toDelete)`；批次記帳的欄位編號與列預覽字串改 `remember`，欄位按鍵重組不再重新 sumOf、parse 後串接。
- `Privacy.kt`：背景鎖定逾時標籤改 `remember(timeout)`；截圖與多工預覽開關兩態標籤 hoist 為常數。
- `Portfolio.kt`：投資／負債按鈕兩態標籤與金額欄標題 hoist 為常數表，名稱、金額欄按鍵不再串接。
- `FavoritePanel.kt`：標題字串改 `remember(income,notes)`；常用列快照（標籤與動作按鈕）改 `remember`，搜尋按鍵重組不再逐列串接 ★ 前綴或 buildList。
- `SchedulePanel.kt`：排程列快照（標題、副標、狀態、動作按鈕）改 `PlanRow` remember，列內 Field 按鍵重組不再逐列 text()／frequency() 串接或 buildList。
- `MainActivity.kt`：定期預留字串改 `remember(reserved)`。
- `Panels.kt`：加密與快照開關兩態標籤、建立帳本模式按鈕標籤 hoist 為常數；主題標題與面板標題改 `remember`；備份說明與儲存按鈕標籤改 `remember(export,encrypted)`。
- `SchedulePanel.kt`：定期扣款列標題改 `remember(lines)`；進階設定按鈕兩態標籤 hoist；結束日標籤改 `remember(end)`。
- `Integration.kt`：Android 通知面板五組開關標籤（每天提醒、常駐通知、到期通知、小工具金額、快速記帳後）hoist 為常數表。
- `DrivePanel.kt`：連結按鈕兩態標籤改 `remember(settings.account)`。
- `SettingsHub.kt`：規則／別名面板收支切換 chips 與欄位標題表 hoist；移除切換與提交按鈕標籤常數化。
- `Vault.kt`：外部資料夾按鈕兩態標籤 hoist。
- 此變更以 versionCode 56 / versionName 1.9.1 發布（功能 commits `633133a`、`56afc07`、bump commit `59e74f9`、tag `v1.9.1`），91 項單元測試、7 項模擬器測試通過，v1.9.0 原地升級驗證資產保留。

## 發布後追加二十四（輸入時快捷鍵，對應 v1.9.2）。

- `Shortcuts.kt`：輸入非空時快捷列改顯示輸入鍵——`@` 在行尾補「 @」觸發分類候選（已含 @ 則不重覆補），`tab` 套用第一個建議（與既有 assist／fillOptions 候選共用），與 ↑↓ 同列；輸入空白時仍顯示自訂快捷鍵分組。不設 ＋－兩鍵。
- 此變更以 versionCode 57 / versionName 1.9.2 發布（功能 commit `70a54c4`、bump commit `af19dbc`、tag `v1.9.2`），91 項單元測試、7 項模擬器測試通過，v1.9.1 原地升級驗證資產保留。

## 已知限制

- 尚未完成實機與真實 Drive 帳號驗收（release notes 已誠實標註）。
- 未量測優化前後的基準數據；本輪以「消除可確定的重複開銷」為主，若後續需要可加 macrobenchmark。
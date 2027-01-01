package dev.teriri.ledger

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import androidx.test.platform.app.InstrumentationRegistry

class DeviceTest {
    private fun <T> LedgerDb.use(block:(LedgerDb)->T):T = try { block(this) } finally { close() }
    @get:Rule val screen = createAndroidComposeRule<MainActivity>()

    // 干净安装会重置 runtime 权限；先授予通知权限，避免排程 Confirm 弹出系统授权框盖住 Activity。
    @Before fun grantNotifications() {
        val instr=InstrumentationRegistry.getInstrumentation()
        instr.uiAutomation.executeShellCommand("pm grant ${instr.targetContext.packageName} android.permission.POST_NOTIFICATIONS").close()
    }

    @Test fun encryptedLifecycle() {
        fun temporaryKey()=java.util.UUID.randomUUID().toString()
        val localKey=temporaryKey()
        val backupKey=temporaryKey()
        val snapshotKey=temporaryKey()
        val testPin=(100000+java.security.SecureRandom().nextInt(899999)).toString()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        screen.waitUntil(20000) { screen.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        // Never edit a pre-existing ledger.
        assumeTrue(screen.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 3)
        val fields = screen.onAllNodes(hasSetTextAction())
        listOf("3000","2000","500").forEachIndexed { i, text -> fields[i].performTextInput(text) }
        screen.onNodeWithText("建立帳本").performScrollTo().performClick()
        fun waitText(value:String) = screen.waitUntil(15000) {
            screen.onAllNodesWithText(value,substring=true).fetchSemanticsNodes().isNotEmpty()
        }
        val vm=screen.runOnIdle { androidx.lifecycle.ViewModelProvider(screen.activity)[CashModel::class.java] }
        fun waitAssets(value:Long) = screen.waitUntil(15000) { !vm.busy && vm.book?.assets==value }
        waitText("3,000")
        screen.onNode(hasSetTextAction()).performTextInput("午餐 1000/3")
        screen.onNodeWithText("Enter").performClick()
        waitText("新備註，請確認分類")
        assertEquals(3000L,vm.book!!.assets)
        screen.onNodeWithText("品項").assertDoesNotExist()
        screen.onNodeWithText("Save").performScrollTo().performClick()
        waitAssets(2666L)
        screen.runOnIdle {
            val selection=vm.rows
            assertEquals(1,selection.size)
            org.junit.Assert.assertSame(selection,vm.rows)
        }
        assertEquals("午餐",vm.book!!.entries.single().note)
        assertEquals("",vm.book!!.entries.single().item)
        fun send(cmd:String) {
            screen.onNode(hasSetTextAction()).performTextReplacement(cmd)
            screen.onNodeWithText("Enter").performClick()
        }
        screen.onNode(hasSetTextAction()).performTextReplacement("1000/3 @餐飲 //")
        waitText("支出 −334")
        waitText("//午餐")
        screen.onNodeWithText("//午餐").performClick()
        screen.waitUntil(5000) { vm.input=="1000/3 @餐飲 //午餐" }
        assertEquals(2666L,vm.book!!.assets)
        screen.onNode(hasSetTextAction()).performTextReplacement("satt")
        screen.onNodeWithText("stat").performClick()
        screen.waitUntil(5000) { vm.input=="stat" }
        send("午餐 334")
        waitText("可能重複記帳")
        screen.onNodeWithText("Cancel").performClick()
        assertEquals(2666L,vm.book!!.assets)
        send("午餐 10;午餐 10")
        waitText("與本批第 1 筆相同")
        screen.onNodeWithText("Confirm · 2").assertIsNotEnabled()
        screen.onNode(isToggleable()).performScrollTo().performClick()
        screen.onNodeWithText("Confirm · 2").assertIsEnabled().performScrollTo().performClick()
        waitAssets(2646L)
        screen.runOnIdle { assertEquals(3,vm.rows.size) }
        send("undo")
        waitAssets(2666L)
        send("午餐 10")
        waitAssets(2656L)
        send("undo")
        waitAssets(2666L)
        send("clear")
        waitText("本月收支餘")
        screen.onNodeWithText("↑").assertExists()
        screen.onNodeWithText("↓").assertExists()
        screen.onNodeWithText("clear").assertExists()
        hiddenKeys.forEach { screen.onNodeWithText(it).assertDoesNotExist() }
        send("home")
        send("alias cf 咖啡 65")
        waitText("已更新別名")
        send("cf")
        waitText("新備註，請確認分類")
        screen.onNodeWithText("Save").performScrollTo().performClick()
        waitAssets(2601L)
        fun bounds(text:String)=screen.onNodeWithText(text,useUnmergedTree=true).fetchSemanticsNode().boundsInRoot
        assertEquals(bounds("午餐").left,bounds("咖啡").left,0.1f)
        assertEquals(bounds("−334").right,bounds("−65").right,0.1f)
        send("昨天 早餐 50 @餐飲;午餐 120")
        screen.onNodeWithText("Confirm · 2").performScrollTo().performClick()
        waitAssets(2431L)
        send("undo")
        waitAssets(2601L)
        send("undo")
        waitAssets(2666L)
        send("= 1250/4+30")
        waitText("342.5")
        send("config week 1")
        screen.waitUntil(15000) { !vm.busy && vm.book?.finance?.prefs?.week==1 }
        send("cat mv - 餐飲 美食")
        screen.onNodeWithText("Confirm").performScrollTo().performClick()
        screen.waitUntil(15000) { !vm.busy && vm.book?.entries?.singleOrNull()?.category=="美食" && vm.messages.any { "已移動分類" in it } }
        send("undo")
        waitAssets(3000L)
        send("redo")
        waitAssets(2666L)
        send("set")
        waitText("設定總覽")
        screen.onNode(hasSetTextAction()).performTextReplacement("cutoff")
        screen.onNodeWithText("帳務換日時間").performScrollTo().performClick()
        screen.onNode(hasSetTextAction() and hasText("00:00")).performTextReplacement("00:01")
        screen.onNodeWithText("Save").performClick()
        screen.waitUntil(15000) { !vm.busy && vm.book?.finance?.cutoff=="00:01" }
        waitText("設定總覽")
        screen.onNode(hasSetTextAction()).performTextReplacement("隱私")
        screen.onNodeWithText("安全鎖與畫面隱私").performScrollTo().performClick()
        waitText("使用 PIN")
        screen.onNodeWithText("Cancel").performClick()
        screen.onNodeWithText("Back").performClick()
        waitText("今日支出")
        send("drive")
        waitText("設定總覽")
        screen.onNode(hasSetTextAction()).performTextReplacement("drive")
        screen.onNodeWithText("Google Drive").performScrollTo().performClick()
        waitText("連結 Google Drive")
        if(com.google.android.gms.common.GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context)!=0) {
            screen.onNodeWithText("連結 Google Drive").performScrollTo().performClick()
            waitText("需要可用的 Google Play 服務")
        }
        screen.onNodeWithText("Cancel").performClick()
        waitText("設定總覽")
        screen.onNodeWithText("Back").performClick()
        waitText("今日支出")
        waitAssets(2666L)
        send("budget cat 美食 400")
        screen.waitUntil(15000) { !vm.busy }
        assertEquals(vm.error,400L,vm.book!!.finance.categoryCaps["美食"])
        send("budget goal 1200")
        screen.waitUntil(15000) { !vm.busy }
        assertEquals(vm.error,1200L,vm.book!!.finance.savingGoal)
        send("budget")
        waitText("每日可用")
        waitText("距目標尚差")
        screen.onNodeWithText("Cancel").performClick()
        send("audit")
        waitText("帳本資料檢查通過")
        screen.onNodeWithText("Cancel").performClick()
        waitAssets(2666L)
        send("asset")
        waitText("投資與負債")
        screen.onNodeWithText("Cancel").performClick()
        send("asset invest 基金 500")
        waitText("確認投資餘額")
        screen.onNodeWithText("Confirm").performScrollTo().performClick()
        waitText("3,166")
        send("asset debt 車貸 4000")
        waitText("確認負債餘額")
        screen.onNodeWithText("Confirm").performScrollTo().performClick()
        screen.waitUntil(10000) { !vm.busy && vm.book!!.finance.portfolio().debts==4000L }
        assertEquals(-834L,vm.book!!.finance.portfolio().net(vm.book!!.assets))
        assertEquals(2666L,vm.book!!.assets)
        val file = context.getDatabasePath("cash.db")
        assertFalse(file.inputStream().use { String(ByteArray(16).also { buf -> it.read(buf) }) }.startsWith("SQLite format"))
        val backup = openLedger(context).use { db ->
            val original = db.load()!!
            assertEquals("美食",original.entries.single().category)
            assertEquals(334L,original.entries.single().amount)
            assertEquals(1,original.finance.prefs.week)
            db.journal().write(TerminalRecord("vaultPassword",localKey))
            db.journal().write(TerminalRecord("vaultKeep","1"))
            db.snapshot(context,true)
            val initial=context.versions().single()
            db.snapshot(context)
            assertEquals(initial,context.versions().single())
            db.snapshot(context,true)
            val rotated=context.versions().single()
            assertNotEquals(initial,rotated)
            assertEquals(original,Backup.read(rotated.readBytes(),localKey))
            db.saveCloud(DriveSettings(account="fake",password=temporaryKey()))
            assertTrue(db.cloud().enabled)
            val manager=context.getSystemService(android.app.NotificationManager::class.java)
            if(manager.areNotificationsEnabled()) {
                context.driveAlert(true)
                screen.waitUntil(5000) { manager.activeNotifications.any { it.id==6 } }
                context.driveAlert(false)
                screen.waitUntil(5000) { manager.activeNotifications.none { it.id==6 } }
            }
            val data = Backup.export(original,backupKey)
            assertEquals(original,Backup.read(data,backupKey))
            val entry = original.entries.single()
            db.modify(entry,entry.copy(amount=350,expression="350"))
            assertEquals(2650L,db.load()!!.assets)
            db.modify(db.load()!!.entries.single(),null)
            assertEquals(3000L,db.load()!!.assets)
            assertTrue(entry.id in db.load()!!.finance.deleted)
            assertTrue(db.load()!!.merge(original,true).entries.isEmpty())
            data
        }
        openLedger(context).use { db ->
            val removed=db.load()!!.finance.deleted
            db.travel(false)
            assertEquals(2650L,db.load()!!.assets)
            val undone=db.load()!!
            assertTrue(undone.entries.single().id in removed)
            assertEquals(removed-undone.entries.single().id,undone.finance.deleted)
            db.travel(true)
            assertEquals(removed,db.load()!!.finance.deleted)
            assertEquals(3000L,db.load()!!.assets)
            assertTrue(runCatching { Backup.read(backup,temporaryKey()) }.isFailure)
            assertTrue(runCatching { Backup.read(backup.copyOf(backup.size-12),backupKey) }.isFailure)
            db.replace(Backup.read(backup,backupKey))
            assertNull(db.journal().read("vaultPassword"))
            assertFalse(db.cloud().enabled)
            val restored=db.load()!!
            assertEquals(400L,restored.finance.categoryCaps["美食"])
            assertEquals(1200L,restored.finance.savingGoal)
            assertEquals(-834L,restored.finance.portfolio().net(restored.assets))
            context.beforeRestore(restored,snapshotKey)
            assertEquals(restored,Backup.read(context.noBackupFilesDir.resolve("before-restore.ledger").readBytes(),snapshotKey))
            assertEquals(restored,restored.merge(restored,true))
            assertEquals(2666L,db.load()!!.assets)
            assertTrue(runCatching { db.modify(null,parseEntry("晚餐 3000",db.load()!!)) }.isFailure)
            assertEquals(2666L,db.load()!!.assets)
        }
        val salt=ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
        val encoded=android.util.Base64.encodeToString(salt+hashPin(testPin,salt),android.util.Base64.NO_WRAP)
        context.privacy.edit().putString("mode","pin").putString("pin",encoded).apply()
        try {
            screen.activityRule.scenario.recreate()
            waitText("已鎖定")
            screen.onNodeWithText("今日支出").assertDoesNotExist()
            screen.onNode(hasSetTextAction()).performTextReplacement((testPin.toInt()+1).toString())
            screen.onNodeWithText("解鎖").performClick()
            waitText("PIN 錯誤")
            screen.onNodeWithText("今日支出").assertDoesNotExist()
            screen.onNode(hasSetTextAction()).performTextReplacement(testPin)
            screen.onNodeWithText("解鎖").performClick()
            waitText("今日支出")
            screen.onNodeWithText("stat").performScrollTo().performClick()
            waitText("本月 · 分類")
            screen.onNodeWithText("月結").performScrollTo().performClick()
            waitText("上月 · 月結")
            screen.onNodeWithText("同期比較").performScrollTo().performClick()
            waitText("比較基準")
            screen.onNodeWithText("Cancel").performClick()
            screen.onNodeWithText("sub").performScrollTo().performClick()
            waitText("定期與預定收支")
            screen.onNodeWithText("Add").performClick()
            screen.onNode(hasSetTextAction() and hasText("價格（可用算式，浮動填 ?）")).performTextReplacement("100+50")
            screen.onNode(hasSetTextAction() and hasText("分類")).performTextReplacement("居家")
            screen.onNode(hasSetTextAction() and hasText("備註（選填）")).performTextReplacement("網路費")
            screen.onNodeWithText("Save").performScrollTo().performClick()
            waitText("確認排程")
            screen.onNodeWithText("Confirm").performClick()
            waitAssets(2516L)
            waitText("已扣")
            assertEquals("網路費",vm.book!!.entries.single { it.recurring }.memo)
            send("stat trend 2000/01/01~2025/12/31")
            waitText("完整報表")
            waitText("2000-01")
            waitText("2025-12")
            screen.onNodeWithText("Cancel").performClick()
            send("sub")
            waitText("Edit")
            screen.onNodeWithText("Edit").performScrollTo().performClick()
            waitText("編輯排程")
            screen.onNodeWithText("進階設定 · 週期、結束日與提醒").performScrollTo().performClick()
            screen.onNode(hasSetTextAction() and hasText("提前提醒天數（0–365）")).performScrollTo().performTextReplacement("5")
            screen.onNode(hasSetTextAction() and hasText("150")).performTextReplacement("180")
            screen.onNodeWithText("Save").performScrollTo().performClick()
            screen.onNodeWithText("Confirm").performClick()
            screen.waitUntil(15000) { !vm.busy && vm.book?.finance?.plans?.singleOrNull()?.amount==180L }
            assertEquals(5,vm.book!!.finance.plans.single().lead)
            assertEquals(2516L,vm.book!!.assets)
            assertEquals(150L,vm.book!!.entries.single { it.recurring }.amount)
        } finally {
            context.privacy.edit().remove("mode").remove("pin").apply()
        }
    }
}

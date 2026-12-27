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

    @Test fun encryptedLifecycle() {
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
        assertEquals("午餐",vm.book!!.entries.single().note)
        assertEquals("",vm.book!!.entries.single().item)
        fun send(cmd:String) {
            screen.onNode(hasSetTextAction()).performTextReplacement(cmd)
            screen.onNodeWithText("Enter").performClick()
        }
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
        val file = context.getDatabasePath("cash.db")
        assertFalse(file.inputStream().use { String(ByteArray(16).also { buf -> it.read(buf) }) }.startsWith("SQLite format"))
        val backup = openLedger(context).use { db ->
            val original = db.load()!!
            assertEquals("美食",original.entries.single().category)
            assertEquals(334L,original.entries.single().amount)
            assertEquals(1,original.finance.prefs.week)
            db.journal().write(TerminalRecord("vaultPassword","local-test-only"))
            db.journal().write(TerminalRecord("vaultKeep","1"))
            db.snapshot(context,true)
            val initial=context.versions().single()
            db.snapshot(context)
            assertEquals(initial,context.versions().single())
            db.snapshot(context,true)
            val rotated=context.versions().single()
            assertNotEquals(initial,rotated)
            assertEquals(original,Backup.read(rotated.readBytes(),"local-test-only"))
            db.saveCloud(DriveSettings(account="fake",password="cloud-test-key"))
            assertTrue(db.cloud().enabled)
            val data = Backup.export(original,"device-test")
            assertEquals(original,Backup.read(data,"device-test"))
            val entry = original.entries.single()
            db.modify(entry,entry.copy(amount=350,expression="350"))
            assertEquals(2650L,db.load()!!.assets)
            db.modify(db.load()!!.entries.single(),null)
            assertEquals(3000L,db.load()!!.assets)
            data
        }
        openLedger(context).use { db ->
            db.travel(false)
            assertEquals(2650L,db.load()!!.assets)
            db.travel(true)
            assertEquals(3000L,db.load()!!.assets)
            assertTrue(runCatching { Backup.read(backup,"wrong-password") }.isFailure)
            db.replace(Backup.read(backup,"device-test"))
            assertNull(db.journal().read("vaultPassword"))
            assertFalse(db.cloud().enabled)
            val restored=db.load()!!
            context.beforeRestore(restored,"snap-test")
            assertEquals(restored,Backup.read(context.noBackupFilesDir.resolve("before-restore.ledger").readBytes(),"snap-test"))
            assertEquals(restored,restored.merge(restored,true))
            assertEquals(2666L,db.load()!!.assets)
            assertTrue(runCatching { db.modify(null,parseEntry("晚餐 3000",db.load()!!)) }.isFailure)
            assertEquals(2666L,db.load()!!.assets)
        }
        val salt=ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
        val encoded=android.util.Base64.encodeToString(salt+hashPin("593641",salt),android.util.Base64.NO_WRAP)
        context.privacy.edit().putString("mode","pin").putString("pin",encoded).apply()
        try {
            screen.activityRule.scenario.recreate()
            waitText("已鎖定")
            screen.onNodeWithText("今日支出").assertDoesNotExist()
            screen.onNode(hasSetTextAction()).performTextReplacement("000000")
            screen.onNodeWithText("解鎖").performClick()
            waitText("PIN 錯誤")
            screen.onNode(hasSetTextAction()).performTextReplacement("593641")
            screen.onNodeWithText("解鎖").performClick()
            waitText("今日支出")
        } finally {
            context.privacy.edit().remove("mode").remove("pin").apply()
        }
    }
}

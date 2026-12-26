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
        waitText("3,000")
        screen.onNode(hasSetTextAction()).performTextInput("午餐 1000/3")
        screen.onNodeWithText("Enter").performClick()
        waitText("2,666")
        fun send(cmd:String) {
            screen.onNode(hasSetTextAction()).performTextReplacement(cmd)
            screen.onNodeWithText("Enter").performClick()
        }
        send("alias cf 咖啡 65")
        waitText("已更新別名")
        send("cf")
        waitText("2,601")
        send("昨天 早餐 50;午餐 120")
        screen.onNodeWithText("Confirm · 2").performScrollTo().performClick()
        waitText("2,431")
        send("undo")
        waitText("2,601")
        send("undo")
        waitText("2,666")
        send("= 1250/4+30")
        waitText("342.5")
        val file = context.getDatabasePath("cash.db")
        assertFalse(file.inputStream().use { String(ByteArray(16).also { buf -> it.read(buf) }) }.startsWith("SQLite format"))
        val backup = openLedger(context).use { db ->
            val original = db.load()!!
            assertEquals(334L,original.entries.single().amount)
            val data = Backup.export(original,"device-test")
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
            db.replace(Backup.read(backup,"device-test"))
            assertEquals(2666L,db.load()!!.assets)
            assertTrue(runCatching { db.modify(null,parseEntry("晚餐 3000",db.load()!!)) }.isFailure)
            assertEquals(2666L,db.load()!!.assets)
        }
    }
}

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
        screen.onNodeWithText("送出").performClick()
        waitText("2,666")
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

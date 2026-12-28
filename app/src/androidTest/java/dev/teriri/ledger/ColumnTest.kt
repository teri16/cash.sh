package dev.teriri.ledger

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ColumnTest {
    @get:Rule val screen=createAndroidComposeRule<MainActivity>()

    @Test fun narrowAndLargeText() {
        val a=Entry("",50,false,"交通","50","加油","2026-12-27T12:00","fixture")
        val b=a.copy(note="這是一個超過欄寬的長備註".repeat(5),amount=10000,category="自訂的超長分類名稱")
        val c=a.copy(note="年費",amount=999999999999L)
        fun bounds(text:String)=screen.onNodeWithText(text,useUnmergedTree=true).fetchSemanticsNode().boundsInRoot
        for((width,font) in listOf(275 to 21,320 to 15,380 to 11)) {
            screen.runOnUiThread {
                screen.activity.setContent {
                    Theme(Prefs(font=font)) {
                        Column(Modifier.width(width.dp)) {
                            TransactionLine(1,a,true)
                            TransactionLine(100,b,true)
                            TransactionLine(1000,c,true)
                        }
                    }
                }
            }
            screen.waitForIdle()
            val note=bounds("加油")
            assertEquals(note.left,bounds(b.note).left,0.1f)
            assertEquals(note.left,bounds("年費").left,0.1f)
            val amount=bounds("−50")
            assertEquals(amount.right,bounds("−10,000").right,0.1f)
            assertEquals(amount.right,bounds("−999,999,999,999").right,0.1f)
            assertTrue(note.right<=amount.left)
            assertTrue(bounds("年費").bottom<=bounds("−999,999,999,999").top)
        }
    }
}

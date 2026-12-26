package dev.teriri.ledger

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35], qualifiers = "zh-rTW")
class LaunchTest {
    @get:Rule val screen = createAndroidComposeRule<MainActivity>()

    @Test fun canOpenAndUseTerminal() {
        screen.onNodeWithText(">_ cash.sh").assertIsDisplayed()
        screen.onNodeWithText("help").performClick()
        screen.onNodeWithText("指令說明", substring = true).assertExists()
        screen.onNodeWithText("clear").performClick()
        screen.onNodeWithText("指令說明", substring = true).assertDoesNotExist()
        screen.onNode(hasSetTextAction()).performTextInput("version")
        screen.onNodeWithText("送出").performClick()
        screen.onNodeWithText("Phase 0", substring = true).assertExists()
    }
}

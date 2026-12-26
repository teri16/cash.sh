package dev.teriri.ledger

import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalTest {
    @Test fun helpIgnoresCaseAndWhitespace() {
        assertTrue(respond(" HELP ").contains("clear"))
    }

    @Test fun entryIsNotReportedAsSaved() {
        assertTrue(respond("晚餐 120").contains("未寫入"))
    }
}

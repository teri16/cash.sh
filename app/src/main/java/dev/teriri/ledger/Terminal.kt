package dev.teriri.ledger

fun respond(input: String): String = when (input.trim().lowercase()) {
    "help" -> "help     指令說明\nversion  版本資訊\nclear    清空畫面"
    "version" -> "cash.sh  0.0.1  /  Phase 0"
    else -> "此版本僅供測試，未寫入帳目。輸入 help 查看指令。"
}

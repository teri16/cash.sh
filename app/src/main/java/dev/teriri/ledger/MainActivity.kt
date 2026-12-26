package dev.teriri.ledger

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { Terminal() }
    }
}

private val mint = Color(0xFF60F5BB)
private val blue = Color(0xFF79C0FF)
private val ink = Color(0xFFE6EDF3)
private val mono = TextStyle(color = ink, fontFamily = FontFamily.Monospace, fontSize = 16.sp)

@Composable
private fun Terminal() {
    var input by rememberSaveable { mutableStateOf("") }
    var history by rememberSaveable { mutableStateOf("❯ version\n" + respond("version")) }
    val scroll = rememberScrollState()
    fun submit(value: String) {
        val command = value.trim()
        if (command.isEmpty()) return
        history = if (command.equals("clear", ignoreCase = true)) "" else
            (history + "\n\n❯ " + command + "\n" + respond(command)).trimStart()
                .lines().takeLast(200).joinToString("\n")
        input = ""
    }
    LaunchedEffect(scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    Column(Modifier.fillMaxSize().background(Color(0xFF0D1117))
        .systemBarsPadding().imePadding().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(">_ cash.sh", style = mono, color = mint, fontSize = 20.sp)
            Text(LocalDate.now().format(DateTimeFormatter.ofPattern("M月d日 E", Locale.TAIWAN)), style = mono)
        }
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("今日支出", style = mono, fontSize = 26.sp)
            Text("—", style = mono, color = Color(0xFFFF7B72), fontSize = 30.sp)
        }
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        Text("測試版 · 尚未開放記帳", style = mono, color = mint)
        Text(history, style = mono, lineHeight = 23.sp,
            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(top = 16.dp))
        HorizontalDivider()
        Row {
            for (name in listOf("help", "version", "clear")) {
                TextButton(onClick = { submit(name) }) { Text(name, style = mono, color = blue) }
            }
        }
        Row {
            Text("❯ ", style = mono, color = mint, modifier = Modifier.padding(top = 12.dp))
            BasicTextField(input, { input = it.take(256) }, singleLine = true,
                modifier = Modifier.weight(1f).padding(vertical = 12.dp), textStyle = mono,
                cursorBrush = SolidColor(mint),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { submit(input) }))
            TextButton(onClick = { submit(input) }) { Text("送出", color = mint) }
        }
    }
}

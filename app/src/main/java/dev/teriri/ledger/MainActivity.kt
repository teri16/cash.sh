package dev.teriri.ledger

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import java.time.format.DateTimeFormatter
import java.util.Locale

val mint = Color(0xFF6EF8BD)
val blue = Color(0xFF79C0FF)
val coral = Color(0xFFFF807A)
val muted = Color(0xFF9CABBD)
val ink = Color(0xFFE6EDF3)
val bg = Color(0xFF0B1017)
val mono = TextStyle(color=ink, fontFamily=FontFamily.Monospace, fontSize=15.sp, lineHeight=22.sp)

class MainActivity : ComponentActivity() {
    private val model by viewModels<CashModel>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            SystemBarStyle.dark(bg.toArgb()))
        setContent {
            MaterialTheme(colorScheme=darkColorScheme(primary=mint, surface=bg, onSurface=ink)) {
                CashScreen(model)
            }
        }
    }
}

@Composable
fun Label(value: String, color: Color = ink, size: Int = 15, modifier: Modifier = Modifier) {
    Text(value, modifier, color=color, style=mono, fontSize=size.sp, lineHeight=(size+7).sp)
}

@Composable
fun PairLine(left: String, right: String, color: Color = ink) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.SpaceBetween) {
        Label(left)
        Label(right,color)
    }
}

@Composable
fun Rule() = HorizontalDivider(Modifier.padding(vertical=8.dp), color=Color(0xFF495462))

@Composable
fun CashScreen(vm: CashModel) {
    Column(Modifier.fillMaxSize().background(bg).systemBarsPadding().imePadding()
        .padding(horizontal=14.dp,vertical=6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically) {
            Label(">_ ",mint,20)
            Text("cash.sh",Modifier.weight(1f),style=mono,fontWeight=FontWeight.Bold,fontSize=20.sp)
            Label(vm.day.format(DateTimeFormatter.ofPattern("M月d日 E",Locale.TAIWAN)), muted,14)
        }
        Rule()
        if (!vm.ready) Label(vm.error.ifBlank { "正在開啟加密帳本…" },muted)
        else if (vm.book == null) Setup(vm)
        else Ledger(vm,vm.book!!)
        if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    if (vm.panel.isNotEmpty()) Panels(vm)
}

@Composable
fun ColumnScope.Ledger(vm: CashModel, book: Book) {
    val summary = remember(book,vm.day) { book.summary(vm.day) }
    val rows = remember(book,vm.day,vm.month) { vm.rows }
    val scroll = rememberLazyListState()
    LaunchedEffect(vm.messages,vm.visible,vm.month,rows.size) {
        if (vm.messages.isEmpty()) scroll.scrollToItem(0)
        else scroll.scrollToItem((if(vm.visible) rows.size+2 else 0)+vm.messages.lastIndex)
    }
    Row(Modifier.fillMaxWidth().clickable { vm.submit("ls") },verticalAlignment=Alignment.CenterVertically) {
        Text("今日支出",Modifier.weight(1f),style=mono,fontSize=23.sp,fontWeight=FontWeight.Bold)
        Text("−$" + summary.today.money(),style=mono,color=coral,
            fontSize=if (summary.today>9999999) 19.sp else 31.sp,fontWeight=FontWeight.Bold)
    }
    Rule()
    LazyColumn(Modifier.weight(1f).fillMaxWidth(),state=scroll) {
        if (vm.visible) {
            item {
                Label("❯ overview",blue)
                PairLine(vm.day.format(DateTimeFormatter.ofPattern("yyyy年MM月")), "TWD",muted)
                PairLine("總資產",summary.assets.money())
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    Label("本月收支餘 ",size=14)
                    Text(buildAnnotatedString {
                        withStyle(SpanStyle(color=mint)) { append("+" + summary.income.money()) }
                        append("/")
                        withStyle(SpanStyle(color=coral)) { append("−" + summary.expense.money()) }
                        append("/" + (summary.income - summary.expense).money())
                    },Modifier.horizontalScroll(rememberScrollState()),style=mono,fontSize=14.sp,maxLines=1)
                }
                Column(Modifier.clickable { vm.submit("budget") }) {
                    val budget = book.settings.budget
                    if (budget == null) PairLine("每月預算","未啟用 · 設定",blue)
                    else {
                        val usage = summary.expense.toDouble()/budget
                        val used = (usage * 16).toInt().coerceIn(0,16)
                        val tint = when { usage >= 1 -> coral; usage >= .7 -> Color(0xFFFFCA70); else -> mint }
                        PairLine("預算餘額",(budget-summary.expense).money(),tint)
                        Label("["+"#".repeat(used)+"-".repeat(16-used)+"] "+
                            (if (usage > 1) "超支 " else "已使用 ") +
                            String.format(Locale.TAIWAN,"%.1f%%",usage*100), tint,13)
                    }
                }
                Spacer(Modifier.height(16.dp))
                Label(if(vm.month) "❯ ls m" else "❯ ls today",blue)
                if (rows.isEmpty()) Label("尚無交易 · 輸入 早餐 50 開始記帳",muted,14)
            }
            itemsIndexed(rows,key={ _,e -> e.id }) { i,e ->
                Row(Modifier.fillMaxWidth().clickable(enabled = !vm.busy) { vm.edit(e) }
                    .padding(vertical=5.dp), verticalAlignment=Alignment.CenterVertically) {
                    Label((i+1).toString().padStart(2,'0')+" ",muted,13)
                    Label(if(vm.month) e.date.substring(5) else e.time.substring(11,16), ink,13)
                    Text("  "+e.item,Modifier.weight(1f),style=mono,maxLines=1,overflow=TextOverflow.Ellipsis)
                    Text(e.category,Modifier.widthIn(max=70.dp),color=muted,fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                    Label((if(e.income) "  +" else "  −")+e.amount.money(),if(e.income) mint else coral,14)
                }
            }
            item { PairLine("共 ${rows.size} 筆","合計 "+rows.sumOf { it.delta }.money(),muted) }
        }
        items(vm.messages) { Label(it, mint,14,Modifier.padding(top=6.dp)) }
    }
    if(vm.error.isNotBlank()) Label(vm.error,coral,14)
    Rule()
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        listOf("首頁" to "home","明細" to "ls","本月" to "ls m","預算" to "budget",
            "復原" to "undo","重做" to "redo","備份" to "backup","還原" to "restore","說明" to "help").forEach { (title,cmd) ->
            Label(title,blue,14,Modifier.clickable(enabled = !vm.busy) { vm.submit(cmd) }.padding(horizontal=9.dp,vertical=9.dp))
        }
    }
    Row(verticalAlignment=Alignment.CenterVertically) {
        Label("❯ ",mint,21)
        BasicTextField(vm.input, { vm.input=it.take(400); vm.error="" },enabled=!vm.busy,
            modifier=Modifier.weight(1f).padding(vertical=10.dp),singleLine=true,
            textStyle=mono,cursorBrush=SolidColor(mint),
            keyboardOptions=KeyboardOptions(imeAction=ImeAction.Send),
            keyboardActions=KeyboardActions(onSend={ vm.submit() }),
            decorationBox={ inner ->
                if(vm.input.isEmpty()) Label("品項 金額 · help",muted,14)
                inner()
            })
        TextButton(enabled=!vm.busy,onClick={ vm.submit() }) { Label("送出",mint) }
    }
}

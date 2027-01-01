package dev.teriri.ledger

import android.os.Bundle
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.*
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import java.time.format.DateTimeFormatter
import java.util.Locale

// DateTimeFormatter is thread-safe; build the patterns once instead of per recomposition.
private val headerDayFormat = DateTimeFormatter.ofPattern("M月d日 E",Locale.TAIWAN)
private val monthHeaderFormat = DateTimeFormatter.ofPattern("yyyy年MM月")

class MainActivity : ComponentActivity() {
    private val model by viewModels<CashModel>()
    var launch by mutableStateOf<android.content.Intent?>(null)
    override fun onNewIntent(intent:android.content.Intent) {
        super.onNewIntent(intent)
        launch=intent
    }
    var locked by androidx.compose.runtime.mutableStateOf(true)
    private var stopped=0L
    override fun onStop() {
        stopped=android.os.SystemClock.elapsedRealtime()
        super.onStop()
    }
    override fun onStart() {
        super.onStart()
        val wait=privacy.getInt("timeout",-1)
        if(stopped>0 && wait>=0 && android.os.SystemClock.elapsedRealtime()-stopped>=wait*1000L &&
            privacy.getString("mode","off")!="off") locked=true
        stopped=0L
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            SystemBarStyle.dark(0xFF0B1017.toInt()))
        installActions()
        if(savedInstanceState==null) launch=intent
        protect()
        locked=privacy.getString("mode","off")!="off"
        setContent {
            Theme(if(locked) Prefs() else model.book?.finance?.prefs ?: Prefs()) {
                if(locked) Unlock(this@MainActivity) else CompositionLocalProvider(LocalHost provides this@MainActivity) {
                    CashScreen(model)
                    LaunchedEffect(launch,model.book,model.busy,model.panel) {
                        if(model.book!=null && !model.busy && model.panel.isEmpty()) {
                            if(model.quickSaved) {
                                model.quickActive=false
                                model.quickSaved=false
                                if(privacy.getBoolean("again",false)) model.quick() else moveTaskToBack(true)
                            } else {
                                val request=launch
                                if(request!=null && request.action!=android.content.Intent.ACTION_MAIN) model.settingsOpen=false
                                launch=null
                                when(request?.action) {
                                    "cash.quick" -> model.quick()
                                    "cash.today" -> model.submit("ls")
                                    "cash.month" -> model.submit("stat")
                                    "cash.cloud" -> { model.settingsOpen=true; model.panel="Google Drive" }
                                    "cash.sub" -> model.submit("sub")
                                    android.content.Intent.ACTION_SEND -> model.quick(runCatching { request.getCharSequenceExtra(android.content.Intent.EXTRA_TEXT)?.take(256)?.toString() }.getOrNull().orEmpty())
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun Label(value: String, color: Color = ink, size: Int = 15, modifier: Modifier = Modifier) {
    val prefs=LocalPrefs.current
    val scaled=(size+prefs.font-15).coerceAtLeast(10)
    Text(value,modifier,color=color,style=mono,fontSize=scaled.sp,lineHeight=(scaled+prefs.space).sp)
}

@Composable
fun PairLine(left: String, right: String, color: Color = ink) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.SpaceBetween) {
        Label(left)
        Label(right,color)
    }
}

@Composable
fun Rule() = HorizontalDivider(Modifier.padding(vertical=8.dp), color=lineColor)

@Composable
fun CashScreen(vm: CashModel) {
    Column(Modifier.fillMaxSize().background(bg).systemBarsPadding().imePadding()
        .padding(horizontal=LocalPrefs.current.margin.dp,vertical=6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically) {
            Label(">_ ",mint,20)
            Text("cash.sh",Modifier.weight(1f),style=mono,fontWeight=FontWeight.Bold,fontSize=20.sp)
            Label(vm.day.format(headerDayFormat), muted,14)
        }
        Rule()
        if (!vm.ready) Label(vm.error.ifBlank { "正在開啟加密帳本…" },muted)
        else if (vm.book == null) Setup(vm)
        else if(vm.settingsOpen) SettingsHub(vm,vm.book!!)
        else Ledger(vm,vm.book!!)
        if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    if (vm.panel.isNotEmpty()) Panels(vm)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ColumnScope.Ledger(vm: CashModel, book: Book) {
    val prefs=LocalPrefs.current
    val focus=remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { if(prefs.keyboard) focus.requestFocus() }
    val summary = remember(book,vm.day) { book.summary(vm.day) }
    val holdings=remember(book) { book.finance.portfolio() }
    val assetLabel=if(holdings.active) "淨資產" else "總資產"
    // 頭部顯示字串只在 holdings 或 summary 變動時重算，不再每次按鍵重組重新串接＋money() 格式化。
    val assetValue=remember(holdings,summary) { holdings.net(summary.assets).money() }
    val reserved=remember(book,vm.day) { book.reserved(vm.day) }
    val rows = vm.rows
    val rowTotal=remember(rows) { rows.sumOf { it.delta } }
    // 歷史列預先串接顯示字串與原始交易；清單重組不再逐列重跑 line()。
    val priorRows=remember(book,vm.previousIds) {
        val ids=vm.previousIds.filter(String::isNotBlank).toSet()
        if(ids.isEmpty()) emptyMap() else buildMap {
            for(row in book.entries.asReversed()) {
                if(row.id in ids) put(row.id,row to row.date+"  "+row.line())
                if(size==ids.size) break
            }
        }
    }
    val scroll = rememberLazyListState()
    LaunchedEffect(vm.previousLines,vm.messages,vm.visible,vm.filter,rows.size) {
        if (vm.messages.isEmpty()) scroll.scrollToItem(vm.previousLines.size)
        else scroll.scrollToItem(vm.previousLines.size+(if(vm.visible) rows.size+2 else 0)+vm.messages.lastIndex)
    }
    Row(Modifier.fillMaxWidth().clickable { vm.submit("ls") },verticalAlignment=Alignment.CenterVertically) {
        BasicText("今日支出",Modifier.weight(36f),style=mono.copy(fontWeight=FontWeight.Bold),
            maxLines=1,autoSize=TextAutoSize.StepBased(9.sp,23.sp))
        val baseStyle=mono
        val todayColor=if(summary.today<0) mint else coral
        BasicText(remember(summary) { (if(summary.today<0) "+$" else "−$")+kotlin.math.abs(summary.today).money() },Modifier.weight(64f),
            style=remember(baseStyle,todayColor) { baseStyle.copy(color=todayColor,fontWeight=FontWeight.Bold,textAlign=TextAlign.End) },
            maxLines=1,autoSize=TextAutoSize.StepBased(7.sp,prefs.large.sp))
    }
    // 無消費標記檢查每次重組不再重新串接日期字串。
    val noSpendToday=remember(book,vm.day) { vm.day.toString() in book.finance.noSpend }
    if(noSpendToday) Label("✓ 今日無消費",mint,13)
    if(summary.scheduled!=0L) PairLine("今日定期扣款",summary.scheduled.expenseText(),if(summary.scheduled<0) mint else coral)
    Rule()
    val density=androidx.compose.ui.platform.LocalDensity.current
    val height=androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.height
    val compact=WindowInsets.ime.getBottom(density)>0 || height<with(density) { 600.dp.roundToPx() }
    // budget() 每次重組都掃描預算表鍵；同一 (book,day) 只解析一次。
    val budgetLimit=remember(book,vm.day) { book.budget(vm.day) }
    if(compact) {
        // 緊湊分支兩行字串只在預算、摘要或預留變動時重算。
        val header=remember(assetLabel,assetValue,budgetLimit,summary,reserved) {
            val balance=budgetLimit?.let { (it-summary.expense-reserved).money() } ?: "未啟用"
            assetLabel+" "+assetValue+" · 預算餘額 "+balance
        }
        val flow=remember(summary) { "本月收支餘 "+"+"+summary.income.money()+"/"+summary.expense.expenseText()+"/"+(summary.income-summary.expense).money() }
        Label(header,mint,13,Modifier.horizontalScroll(rememberScrollState()))
        Label(flow,ink,13,Modifier.horizontalScroll(rememberScrollState()))
    } else {
        // 概覽日期與摘要 AnnotatedString 只在日期或摘要變動時重算。
        val headerDate=remember(vm.day) { vm.day.format(monthHeaderFormat)+" · TWD" }
        PairLine("❯ overview",headerDate,muted)
        PairLine(assetLabel,assetValue)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Label("本月收支餘 ",size=14)
            val incomeColor=mint
            val expenseColor=if(summary.expense<0) mint else coral
            Text(remember(summary,incomeColor,expenseColor) { buildAnnotatedString {
                withStyle(SpanStyle(color=incomeColor)) { append("+" + summary.income.money()) }
                append("/")
                withStyle(SpanStyle(color=expenseColor)) { append(summary.expense.expenseText()) }
                append("/" + (summary.income - summary.expense).money())
            } },Modifier.horizontalScroll(rememberScrollState()),style=mono,fontSize=14.sp,maxLines=1)
        }
        Column(Modifier.clickable { vm.submit("budget") }) {
            if (budgetLimit == null) PairLine("每月預算","未啟用 · 設定",blue)
            else {
                // 預算餘額與進度條字串只在預算、摘要或預留變動時重算；
                // 輸入欄按鍵重組不再重複 money() 格式化＋字串Repeat＋format。
                val budgetText=remember(budgetLimit,summary,reserved) {
                    val usage=(summary.expense+reserved).toDouble()/budgetLimit
                    val used=(usage*16).toInt().coerceIn(0,16)
                    Triple((budgetLimit-summary.expense-reserved).money(),
                        "["+"#".repeat(used)+"-".repeat(16-used)+"] "+
                            (if (usage > 1) "超支 " else "已使用 ") +
                            String.format(Locale.TAIWAN,"%.1f%%",usage*100),usage)
                }
                val reservedText=remember(reserved) { reserved.money() }
                if(reserved>0) PairLine("定期預留",reservedText,muted)
                val tint = when { budgetText.third >= 1 -> coral; budgetText.third >= .7 -> amber; else -> mint }
                PairLine("預算餘額",budgetText.first,tint)
                Label(budgetText.second,tint,13)
            }
        }
    }
    RecurringOverview(vm,book)
    if(vm.cloudWarning) Label("! 雲端備份失敗 · 查看設定",amber,14,Modifier.clickable {
        vm.settingsOpen=true
        vm.panel="Google Drive"
    })
    Rule()
    LazyColumn(Modifier.weight(1f).fillMaxWidth().pointerInput(prefs) {
        if(prefs.zoom) awaitEachGesture {
            awaitFirstDown(requireUnconsumed=false)
            var factor=1f
            do {
                val event=awaitPointerEvent()
                // 短路的雙指計數：指針事件頻繁，找到 2 指即停止掃描。
                var pressed=0
                for(c in event.changes) if(c.pressed && ++pressed>=2) break
                if(pressed>=2) {
                    factor*=event.calculateZoom()
                    event.changes.forEach { it.consume() }
                }
            } while(event.changes.any { it.pressed })
            val newSize=(prefs.font*factor+0.5f).toInt().coerceIn(11,21)
            if(newSize!=prefs.font && !vm.busy) vm.preferences(prefs.copy(font=newSize))
        }
    },state=scroll) {
        itemsIndexed(vm.previousLines) { index,line ->
            val id=vm.previousIds.getOrNull(index).orEmpty()
            val cmd=line.startsWith("❯ ")
            val prior=priorRows[id]
            if(prior!=null && line==prior.second) {
                TransactionLine(null,prior.first,true,Modifier.combinedClickable(enabled=!vm.busy,onClick={},onLongClick={ vm.edit(prior.first) }))
            } else Label(line, if(cmd) blue else muted,14,Modifier.fillMaxWidth().combinedClickable(
                enabled=(cmd || id.isNotBlank()) && !vm.busy,
                onClick={ if(cmd) vm.replay(line.drop(2)) },
                onLongClick=if(id.isBlank()) null else ({
                    val row=book.entries.find { it.id==id }
                    if(row==null) vm.error="原交易已刪除" else vm.edit(row)
                })
            ))
        }
        if (vm.visible) {
            item {
                Label("❯ "+if(vm.filter=="ls") "ls today" else vm.filter,blue)
                if (rows.isEmpty()) Label("尚無交易 · 輸入 50 @餐飲 開始記帳",muted,14)
            }
            itemsIndexed(rows,key={ _,e -> e.id }) { i,e ->
                TransactionLine(i+1,e,vm.filter!="ls" && vm.filter!="ls today",
                    Modifier.clickable(enabled=!vm.busy) { vm.edit(e) })
            }
            item {
                // 列數與合計字串只在清單變動時重算。
                val counts=remember(rows,rowTotal) { "共 ${rows.size} 筆" to "合計 "+rowTotal.money() }
                PairLine(counts.first,counts.second,muted)
            }
        }
        items(vm.messages) { line ->
            val cmd=line.startsWith("❯ ")
            Label(line, if(cmd) blue else mint,14,Modifier.fillMaxWidth().clickable(enabled=cmd && !vm.busy) {
                vm.replay(line.drop(2))
            }.padding(top=6.dp))
        }
    }
    if(vm.error.isNotBlank()) Label(vm.error,coral,14)
    Rule()
    Toolbar(vm,book)
    Row(verticalAlignment=Alignment.CenterVertically) {
        Label("❯ ",mint,21)
        BasicTextField(vm.input, { vm.input=it.take(1200); vm.error="" },enabled=!vm.busy,
            modifier=Modifier.weight(1f).focusRequester(focus).padding(vertical=10.dp),singleLine=true,
            textStyle=mono,cursorBrush=SolidColor(mint),
            keyboardOptions=KeyboardOptions(imeAction=ImeAction.Send,keyboardType=KeyboardType.Text,autoCorrect=false),
            keyboardActions=KeyboardActions(onSend={ vm.submit() }),
            decorationBox={ inner ->
                if(vm.input.isEmpty()) Label("金額 @分類 //備註 · help",muted,14)
                inner()
            })
        TextButton(enabled=!vm.busy,onClick={ vm.submit() }) { Label("Enter",mint) }
    }
}

@Composable
internal fun TransactionLine(index:Int?,e:Entry,showDate:Boolean,modifier:Modifier=Modifier) {
    val style=mono
    val small=(LocalPrefs.current.font-2).sp
    // 金額字串與樣式只在該筆變動時重建；amount.length 只計算一次。
    val amount=remember(e) { (if(e.income) "+" else "−")+e.amount.money() }
    val amountColor=if(e.income) mint else coral
    val amountStyle=remember(e,style,amountColor) {
        style.copy(color=amountColor,textAlign=TextAlign.End,fontFeatureSettings="tnum")
    }
    val mutedColor=muted
    val mutedStyle=remember(style,mutedColor) { style.copy(color=mutedColor) }
    // 列號、日期與分類字串只在該列變動時重建；縮放或忙碌狀態重組不再重新串接。
    val indexText=remember(index) { index?.toString()?.padStart(2,'0').orEmpty() }
    val dateText=remember(e,showDate) { if(showDate) e.date.substring(2).replace("-","/") else e.time.substring(11,16) }
    val categoryText=remember(e) { (if(e.refundOf!=null) "退款 " else "")+e.category }
    // Every column is a share of the whole row, independent of its text.
    BoxWithConstraints(modifier.fillMaxWidth().padding(vertical=if(index==null) 1.dp else 5.dp)) {
        val minimumWidth=with(androidx.compose.ui.platform.LocalDensity.current) { (amount.length*6).sp.toDp() }
        val wrap=amount.length>11 || minimumWidth>maxWidth*0.27f
        Column {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            BasicText(indexText,Modifier.weight(8f).padding(end=3.dp),
                style=mutedStyle,maxLines=1,autoSize=TextAutoSize.StepBased(6.sp,small))
            BasicText(dateText,
                Modifier.weight(24f).padding(end=5.dp),style=style,maxLines=1,
                autoSize=TextAutoSize.StepBased(7.sp,small))
            Text(categoryText,
                Modifier.weight(19f).padding(end=5.dp),style=style,color=categoryColor(LocalPrefs.current.categoryTint[(if(e.income && e.refundOf==null) "+" else "-")+e.category]),maxLines=1,overflow=TextOverflow.Ellipsis)
            Text(e.memo,Modifier.weight(22f).padding(end=4.dp),style=style,color=muted,
                fontSize=small,maxLines=1,overflow=TextOverflow.Ellipsis)
            if(!wrap) BasicText(amount,Modifier.weight(27f),style=amountStyle,
                maxLines=1,autoSize=TextAutoSize.StepBased(7.sp,(LocalPrefs.current.font-1).sp))
            else Spacer(Modifier.weight(27f))
        }
        if(wrap) BasicText(amount,Modifier.fillMaxWidth(),style=amountStyle,
            maxLines=1,autoSize=TextAutoSize.StepBased(7.sp,(LocalPrefs.current.font-1).sp))
    }
}
}

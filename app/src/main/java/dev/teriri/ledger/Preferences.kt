package dev.teriri.ledger

import kotlinx.serialization.Serializable
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*

val themes=linkedMapOf(
    "Modern" to "0B1017 E6EDF3 9CABBD 6EF8BD 79C0FF FF807A 495462 FFCA70",
    "AMOLED" to "000000 FFFFFF ABC1D0 66FFBB 75CFFF FF817A 465665 FFC980",
    "Dracula" to "282A36 F8F8F2 B4B9D1 50FA7B BD93F9 FF8080 6272A4 FFB86C",
    "Amber" to "171107 FFECC5 D2AF79 FFC04A FFDC94 FF8875 765D32 FFD04B",
    "Hacker" to "040A06 BFFFD3 94C5A5 39FF75 8DF5CA FF947A 28663C E1F578",
    "Mono" to "111111 F5F5F5 AAAAAA FFFFFF DDDDDD C9C9C9 666666 EEEEEE"
)

private val palettePattern = Regex("[0-9a-fA-F]{6}( [0-9a-fA-F]{6}){7}")

@Serializable
data class Prefs(
    val palette:String=themes.getValue("Modern"), val font:Int=15, val face:Int=0,
    val bold:Boolean=false,val space:Int=7,val margin:Int=14,val large:Int=31,
    val zoom:Boolean=true,val week:Int=7,val feedback:Int=0,val quick:Int=9,
    val incomeOptions:List<String> = incomeCategories,
    val rows:Int=1,val keyboard:Boolean=false,val categories:List<String> = expenseCategories,
    val categoryOrder:List<String> = emptyList(), val categoryTint:Map<String,String> = emptyMap(),
    val pinnedNotes:List<String> = emptyList(), val hiddenNotes:Set<String> = emptySet()
) {
    fun validate() {
        checkInput(palette.matches(palettePattern) &&
            font in 11..21 && face in 0..2 && space in 2..12 && margin in 4..28 && large in 20..40 &&
            week in 1..7 && feedback in 0..2 && quick in 1..24 && rows in 1..3 &&
            categories.isNotEmpty() && incomeOptions.isNotEmpty() && (categories+incomeOptions).all { it.isNotBlank() && it.length<=32 },"設定值超出範圍")
        checkInput((categoryOrder+categoryTint.keys).all { it.length in 2..33 } &&
            (pinnedNotes+hiddenNotes).all { it.length in 2..325 },"分類或備註偏好格式錯誤")
        val colors=palette.split(" ")
        checkInput(colors.drop(1).none { it.equals(colors.first(),true) },"文字、分隔線及背景需使用不同顏色")
    }
    fun config(key:String,value:String):Prefs {
        fun toggle()=when(value) { "on","true" -> true; "off","false" -> false; else -> throw IllegalArgumentException("on / off") }
        val p=when(key) {
            "theme" -> copy(palette=requireNotNull(themes.entries.find { it.key.equals(value,true) }?.value) { "主題："+themes.keys.joinToString() })
            "colors" -> copy(palette=value)
            "font.size","font" -> copy(font=value.toInt())
            "large" -> copy(large=value.toInt())
            "face" -> copy(face=value.toInt())
            "bold" -> copy(bold=toggle())
            "zoom" -> copy(zoom=toggle())
            "keyboard.auto" -> copy(keyboard=toggle())
            "spacing" -> copy(space=value.toInt())
            "padding" -> copy(margin=value.toInt())
            "week" -> copy(week=value.toInt())
            "feedback" -> copy(feedback=value.toInt())
            "quick" -> copy(quick=value.toInt())
            "rows" -> copy(rows=value.toInt())
            else -> throw IllegalArgumentException("輸入 config 查看可用設定")
        }
        p.validate()
        return p
    }
}

val LocalPrefs=staticCompositionLocalOf { Prefs() }
// 選項清單只建一次；面板重組不再配置。
private val themeKeys=themes.keys.toList()
private val themeValues=themes.values.toList()
private val faceLabels=listOf("Mono","Sans","Serif")
private val weekLabels=listOf("Mon","Tue","Wed","Thu","Fri","Sat","Sun")
private val feedbackLabels=listOf("Short","Normal","Full")
private val LocalColors=staticCompositionLocalOf { themes.getValue("Modern").split(" ").map { Color(it.toInt(16) or 0xff000000.toInt()) } }
val bg:Color @Composable get()=LocalColors.current[0]
val ink:Color @Composable get()=LocalColors.current[1]
val muted:Color @Composable get()=LocalColors.current[2]
val mint:Color @Composable get()=LocalColors.current[3]
val blue:Color @Composable get()=LocalColors.current[4]
val coral:Color @Composable get()=LocalColors.current[5]
val lineColor:Color @Composable get()=LocalColors.current[6]
val amber:Color @Composable get()=LocalColors.current[7]
// 字體面清單只建一次；mono TextStyle 依 (prefs,colors) 快取，
// 不再每次 Label()／TransactionLine 取用時重建。
private val faces=listOf(FontFamily.Monospace,FontFamily.SansSerif,FontFamily.Serif)
val mono:TextStyle @Composable get() {
    val prefs=LocalPrefs.current
    val colors=LocalColors.current
    return remember(prefs,colors) {
        TextStyle(color=colors[1],fontFamily=faces[prefs.face],fontSize=prefs.font.sp,
            lineHeight=(prefs.font+prefs.space).sp,fontWeight=if(prefs.bold) FontWeight.Bold else FontWeight.Normal)
    }
}

@Composable
fun Theme(prefs:Prefs,content:@Composable ()->Unit) {
    val colors=remember(prefs.palette) { prefs.palette.split(" ").map { Color(it.toInt(16) or 0xff000000.toInt()) } }
    CompositionLocalProvider(LocalPrefs provides prefs,LocalColors provides colors) {
        MaterialTheme(colorScheme=darkColorScheme(primary=mint,surface=bg,onSurface=ink,background=bg,onPrimary=bg),
            content=content)
    }
}

@Composable
private fun Choices(labels:List<String>, selected:Int, change:(Int)->Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        labels.forEachIndexed { index,label ->
            TextButton(onClick={ change(index) }) { Text(label,color=if(index==selected) mint else muted) }
        }
    }
}

@Composable
fun PreferencesPanel(vm:CashModel) {
    var p by remember { mutableStateOf(vm.book!!.finance.prefs) }
    val valid=runCatching { p.validate() }.isSuccess
    Label("外觀 · theme",muted)
    Choices(themeKeys,themes.values.indexOf(p.palette)) { p=p.copy(palette=themeValues[it]) }
    Label("六位色碼 · 背景 文字 次色 收入 指令 支出 線條 警告",muted,12)
    Field("自訂配色",p.palette) { p=p.copy(palette=it.replace("#","")) }
    if(valid) Theme(p) {
        Row(Modifier.fillMaxWidth().background(bg).padding(8.dp)) {
            Label("❯ ",mint); Label("ls  ",blue); Label("午餐  "); Label("−120",coral)
        }
    }
    Choices(faceLabels,p.face) { p=p.copy(face=it) }
    fun update(key:String,value:Int) { p=p.copy(palette=Prefs().palette).config(key,value.toString()).copy(palette=p.palette) }
    // 數值列只在字級、金額、行距、留白、備註數或列數變動時重建；
    // 自訂配色欄按鍵不再重配置六組 Triple。
    val values=remember(p.font,p.large,p.space,p.margin,p.quick,p.rows) {
        listOf(Triple("字級 · font",p.font,11..21),Triple("金額 · large",p.large,20..40),
            Triple("行距 · spacing",p.space,2..12),Triple("留白 · padding",p.margin,4..28),
            Triple("備註數 · quick",p.quick,1..24),Triple("快捷列 · rows",p.rows,1..3))
    }
    values.forEach { (name,value,range) ->
        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
            Text("$name  $value",Modifier.weight(1f))
            TextButton(onClick={ update(name.substringAfterLast(' '),value-1) },enabled=value>range.first){Text("−")}
            TextButton(onClick={ update(name.substringAfterLast(' '),value+1) },enabled=value<range.last){Text("+")}
        }
    }
    Row {
        TextButton(onClick={p=p.copy(zoom=!p.zoom)}) {Text("Zoom "+if(p.zoom) "ON" else "OFF")}
        TextButton(onClick={p=p.copy(bold=!p.bold)}) {Text("Bold "+if(p.bold) "ON" else "OFF")}
    }
    TextButton(onClick={p=p.copy(keyboard=!p.keyboard)}) {Text("Keyboard "+if(p.keyboard) "ON" else "OFF")}
    Label("每週起始日 · week")
    Choices(weekLabels,p.week-1) { p=p.copy(week=it+1) }
    Label("成功訊息 · 精簡／標準／詳細")
    Choices(feedbackLabels,p.feedback) { p=p.copy(feedback=it) }
    if(!valid) Label("請檢查設定範圍及配色",coral)
    Row {
        Button(onClick={vm.preferences(p)},enabled=valid && !vm.busy) {Text("Save")}
        TextButton(onClick={p=Prefs(categories=p.categories,incomeOptions=p.incomeOptions)}) {Text("Reset")}
        TextButton(onClick={vm.panel="快捷列"}) {Text("Keys")}
    }
}

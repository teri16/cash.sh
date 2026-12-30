package dev.teriri.ledger

import java.time.*
import java.time.temporal.TemporalAdjusters
import kotlinx.serialization.Serializable

// Shared, precompiled patterns: these run on every keystroke and command submission.
internal val SPACES = Regex("""\s+""")
private val aliasName = Regex("""[\p{L}][\p{L}0-9_-]{0,23}""")
private val daysAgo = Regex("""\d{1,4}天前""")
private val weekDayWord = Regex("""[上本]週[日天一二三四五六]""")
private val lastMonthDay = Regex("""上個?月\d{1,2}[日號]""")
private val fullDate = Regex("""\d{4}[-/]\d{1,2}[-/]\d{1,2}""")
private val shortDate = Regex("""\d{1,2}/\d{1,2}""")
private val optionFlag = Regex("""\s+-(c|d)\s+(\S+)""")
private val clockTime = Regex("""\d{1,2}:\d{2}""")
private val dayRange = Regex("""[1-9]\d{0,3}d""")
private val yearMonthSlash = Regex("""\d{4}/\d{1,2}""")

val commands = listOf("set","android","zero","privacy","home","overview","ls","ls m","ls y","ls w","ls year","ls 7d","find",
    "add","edit","cp","rm","undo","redo","budget","version","audit","help","history",
    "alias","unalias","rule","rule ls","clear","cls","asset","cat","config","about","stat","stat top","stat close","ls audit","stat compare","stat trend","stat year","stat cat","export","sub","sub next","refund","asset set","asset history","asset invest","asset debt","asset list","asset values","budget warn","budget cat","budget goal","budget set","cutoff","limit")
val reserved = commands + legacyBackupKeys + listOf("stat","sub","refund","rule","export","import","startup","lock")
fun validAlias(name:String, body:String,existing:Boolean=false) = name.matches(aliasName) &&
    (name !in reserved || existing && name in setOf("drive","set")) && body.isNotBlank() && body.length <= 256 && !body.contains('\n')

fun expand(raw:String, aliases:Map<String,String>):String {
    var result=raw.trim()
    val visited=mutableSetOf<String>()
    while (true) {
        val word=result.substringBefore(' ')
        val expansion=aliases[word] ?: return result
        checkInput(visited.add(word) && visited.size<=10,"別名形成循環或超過 10 層")
        result=expansion+result.removePrefix(word)
    }
}

@Serializable
data class Session(val date:String="", val history:List<String> = emptyList(),
    val lines:List<String> = emptyList(), val previous:List<String> = emptyList(), val filter:String="ls", val visible:Boolean=true,val previousIds:List<String> = emptyList())

private fun weekStart(day:LocalDate,week:Int)=day.with(TemporalAdjusters.previousOrSame(DayOfWeek.of(week)))

private fun dateOf(word:String, day:LocalDate,week:Int):LocalDate? {
    val num=word.filter(Char::isDigit).toIntOrNull()
    val parts=word.split('/','-')
    return when {
        word=="今天" -> day
        word=="昨天" -> day.minusDays(1)
        word=="前天" -> day.minusDays(2)
        word.matches(daysAgo) -> day.minusDays(num!!.toLong())
        word.matches(weekDayWord) ->
            weekStart(day,week).minusWeeks(if(word.startsWith("上")) 1 else 0)
                .plusDays((("日一二三四五六".indexOf(word.last()).coerceAtLeast(0)-week+7)%7).toLong())
        word.matches(lastMonthDay) -> day.minusMonths(1).withDayOfMonth(num!!)
        word.matches(fullDate) ->
            LocalDate.of(parts[0].toInt(),parts[1].toInt(),parts[2].toInt())
        word.matches(shortDate) -> LocalDate.of(day.year,parts[0].toInt(),parts[1].toInt())
        word in listOf("上個月","上月","上週","明天","後天","下週") -> throw IllegalArgumentException("請指定明確的過去日期")
        else -> null
    }
}

fun datedEntry(raw:String, book:Book, today:LocalDate):Entry {
    var text=raw.removePrefix("add ").trim()
    var explicit:String?=null
    var cat=""
    text=optionFlag.replace(text.substringBefore("//")) {
        if(it.groupValues[1]=="d") explicit=it.groupValues[2] else cat=" @"+it.groupValues[2]
        ""
    }.trim()+cat+if("//" in text) " //"+text.substringAfter("//") else ""
    val token=text.substringBefore(' ')
    // A leading fraction followed by just an item is an expression, not a date.
    val fraction=token.matches(shortDate) &&
        text.substringAfter(' ',"").none(Char::isDigit)
    val date=when {
        explicit!=null -> requireNotNull(dateOf(explicit!!,today,book.finance.prefs.week)) { "日期格式錯誤" }
        fraction -> null
        else -> dateOf(token,today,book.finance.prefs.week)
    }
    if (date!=null && explicit==null) text=text.removePrefix(token).trim()
    val clock=text.substringBefore(' ')
    val time=if(clock.matches(clockTime)) {
        text=text.removePrefix(clock).trim()
        LocalTime.of(clock.substringBefore(':').toInt(),clock.substringAfter(':').toInt())
    } else LocalTime.now()
    val day=date ?: today
    checkInput(!day.isAfter(today),"未來交易尚未開放")
    val row=parseEntry(text,book)
    val specified='@' in text.substringBefore("//")
    val category=if(specified) row.category else book.confirmedCategory(row.memo,row.income)
        ?: row.category.ifBlank { book.suggest(row.memo,row.income) }
    return row.copy(time=day.atTime(time).toString(),date=day.toString(),category=category)
}

fun query(rows:List<Entry>, cmd:String, today:LocalDate,week:Int=7,deleted:Set<String> = emptySet()):List<Entry> {
    if(cmd=="ls audit") return rows.filter { it.date!=it.time.take(10) || it.id in deleted }
    val args=cmd.split(SPACES).drop(1)
    if(cmd.startsWith("find ")) {
        val month=args.lastOrNull()=="-m"
        val key=(if(month) args.dropLast(1) else args).joinToString(" ")
        checkInput(key.isNotBlank(),"請輸入搜尋字詞")
        val monthKey=YearMonth.from(today).toString()
        return rows.filter { (it.item+" "+it.note+" "+it.category).contains(key,true) &&
            (!month || it.date.startsWith(monthKey)) }
    }
    val cat=args.find { it.startsWith('@') }?.drop(1)
    val sign=args.find { it=="+" || it=="-" }
    val ranges=args.filterNot { it.startsWith('@') || it=="+" || it=="-" }
    checkInput(ranges.size<=1,"一次只可查詢一個日期區間")
    val period=ranges.firstOrNull() ?: "today"
    fun exact(s:String)=requireNotNull(dateOf(s,today,week)) { "日期格式錯誤" }
    val span=when {
        period=="today" -> today..today
        period=="y" -> today.minusDays(1)..today.minusDays(1)
        period=="w" -> weekStart(today,week)..today
        period=="m" -> today.withDayOfMonth(1)..today
        period=="year" -> today.withDayOfYear(1)..today
        period.matches(dayRange) -> today.minusDays(period.dropLast(1).toLong()-1)..today
        period.matches(yearMonthSlash) -> YearMonth.of(period.take(4).toInt(),period.drop(5).toInt()).run { atDay(1)..atEndOfMonth() }
        '~' in period -> exact(period.substringBefore('~'))..exact(period.substringAfter('~'))
        else -> exact(period).let { it..it }
    }
    checkInput(!span.isEmpty(),"日期區間順序錯誤")
    val first=span.start.toString()
    val last=span.endInclusive.toString()
    return rows.filter { it.date>=first && it.date<=last && (cat==null || it.category==cat) &&
        (sign==null || it.income==(sign=="+")) }
}

fun eligibleReplay(cmd:String) = cmd.startsWith("=") || cmd.substringBefore(' ') in
    setOf("ls","find","help","overview","stat","version","about") || cmd in setOf("alias","cat","asset","asset history")

fun selectedRows(arg:String, rows:List<Entry>):List<Entry> {
    fun index(s:String)=requireNotNull(s.toIntOrNull()?.takeIf { it in 1..rows.size }) { "請指定清單中的有效編號" }
    return arg.split(SPACES).flatMap {
        val first=index(it.substringBefore('~'))
        val last=index(it.substringAfter('~'))
        checkInput(last>=first && last-first<100,"每次最多 100 筆，請檢查範圍")
        rows.subList(first-1,last)
    }.distinctBy { it.id }.also { checkInput(it.size<=100,"每次最多 100 筆") }
}

val helpText="""50 @餐飲 //早餐 · +45000 @薪資 · 飲料 65*2
昨天 18:30 午餐 100 @餐飲 //備註
早餐 50;午餐 120 · = 1250/4+30
金額後輸入 @ 選分類、// 選備註
!關鍵字 搜尋歷史 · 點選建議帶入輸入列
ls today / y / w / m / year / 7d
ls 12/01~12/15 · ls m @餐飲
find 咖啡 -m · asset 投資與負債 · cat 分類
asset invest 名稱 市值 · asset debt 名稱 未償餘額
asset list 淨資產 · asset values 估值歷史
edit 1 編輯 · rm 1~3 刪除 · cp 1 複製
undo 復原 · redo 重做 · budget 預算
每月28日 Netflix 320 · 每2個月 電費 ?
sub 管理定期扣款 · 日期、價格、分類、備註
sub all 查看編號 · sub next / pay / skip / pause / resume / rm
明天 早餐 50 · refund 1 30 · asset set 5000
audit 帳本檢查（唯讀） · ls audit 異常清單
stat close 上月月結 · stat close 2026-11
budget cat 餐飲 5000 · budget goal 10000 · 0 停用
cutoff 04:00 · limit 5000 · budget warn 70 90 100
home 置頂總覽 · stat 分類與比較分析
stat d / w / m / q / year / 30d
stat cat / top / compare / trend / asset
stat @餐飲 --daily · set → 報表匯出
alias cf 咖啡 65 · unalias cf
cat add - 美食 · cat mv - 餐飲 美食
rule ls · rule add 麥當勞 餐飲 · rule rm 麥當勞
history 歷史 · history clear 清除輸入紀錄
set → 備份與資料 · 本機備份、Google Drive、還原
privacy 安全鎖 · android 提醒與小工具 · zero 今日無消費
home 首頁 · clear 清空畫面 · set 設定總覽 · config 外觀
config theme AMOLED · config font 16 · config toolbar"""

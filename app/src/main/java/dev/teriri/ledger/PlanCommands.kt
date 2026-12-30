package dev.teriri.ledger

import java.time.*
import java.time.temporal.TemporalAdjusters
import java.util.UUID

private val scheduleFlags=Regex("""(?:^|\s)(manual|auto|lead=\d+|end=\S+)(?=\s|$)""")
private val weeklyToken=Regex("每週[一二三四五六日天]")
private val monthlyToken=Regex("""每月(\d{1,2}[日號]|底)""")
private val everyMonths=Regex("""每\d+個?月""")
private val yearlyToken=Regex("""每年\d+月\d+[日號]""")
private val onceDate=Regex("""\d{4}[-/]\d{1,2}[-/]\d{1,2}|\d{1,2}/\d{1,2}""")
private val englishSchedule=Regex("""(.+)\s+(\S+)\s+(monthly|weekly|yearly)\s+(\S+)""")
private val amountPlaceholder=Regex("""(?<!\S)([+-]?)\?(?!\S)""")
private val planDate=Regex("""(\d{4}[-/])?\d{1,2}[-/]\d{1,2}""")

fun schedule(raw:String,book:Book,today:LocalDate):Schedule {
    val flags=scheduleFlags
    val main=raw.substringBefore("//").trim()
    val memo=if("//" in raw) " //"+raw.substringAfter("//") else ""
    val args=flags.findAll(main).map { it.groupValues[1] }.toList()
    checkInput(args.count { it=="manual" || it=="auto" }<=1 &&
        args.count { it.startsWith("lead=") }<=1 && args.count { it.startsWith("end=") }<=1,"排程選項不可重複")
    val text=flags.replace(main,"").trim()
    val token=text.substringBefore(' ')
    var body=text.substringAfter(' ',"")
    var anchor=0
    var interval=1
    var first=today
    val unit=when {
        token=="明天" || token=="後天" -> {
            first=today.plusDays(if(token=="明天") 1 else 2)
            "once"
        }
        token=="每日" || token=="每天" -> "day"
        token.matches(weeklyToken) -> {
            val weekday="一二三四五六日".indexOf(token.last()).let { if(it<0) 7 else it+1 }
            first=today.with(TemporalAdjusters.nextOrSame(DayOfWeek.of(weekday)))
            "week"
        }
        token.matches(monthlyToken) -> {
            anchor=if(token=="每月底") 31 else token.filter(Char::isDigit).toInt()
            checkInput(anchor in 1..31,"每月日期需介於 1 到 31")
            first=today.withDayOfMonth(minOf(anchor,today.lengthOfMonth()))
            if(first<today) first=today.plusMonths(1).run { withDayOfMonth(minOf(anchor,lengthOfMonth())) }
            "month"
        }
        token.matches(everyMonths) -> {
            interval=token.filter(Char::isDigit).toInt()
            anchor=today.dayOfMonth
            "month"
        }
        token.matches(yearlyToken) -> {
            val month=token.substringAfter("年").substringBefore("月").toInt()
            anchor=token.substringAfter("月").dropLast(1).toInt()
            MonthDay.of(month,anchor)
            first=MonthDay.of(month,anchor).atYear(today.year)
            if(first<today) first=MonthDay.of(month,anchor).atYear(today.year+1)
            "year"
        }
        token.matches(onceDate) -> {
            val parts=token.split('/','-').map { it.toInt() }
            first=LocalDate.of(if(parts.size==2) today.year else parts[0],parts[parts.size-2],parts.last())
            checkInput(first>=today,"預定日期不可早於今天")
            "once"
        }
        else -> {
            val match=englishSchedule.matchEntire(text)
                ?: throw IllegalArgumentException("例：每月28日 Netflix 320 @訂閱 或 sub add Netflix 320 monthly 28")
            val (item,value,period,date)=match.destructured
            val prefix=when(period) {
                "monthly" -> "每月"+date+"日"
                "weekly" -> "每週"+"一二三四五六日".getOrNull((date.toIntOrNull() ?: 0)-1).let { requireNotNull(it) }
                else -> "每年"+date.replace("/","月")+"日"
            }
            return schedule("$prefix $item $value "+args.joinToString(" ")+memo,book,today)
        }
    }
    val amountPart=body.substringBefore('@')
    val placeholder=amountPlaceholder
    val floating=placeholder.containsMatchIn(amountPart)
    checkInput(placeholder.findAll(amountPart).count()<=1,"只能指定一個浮動金額")
    if(floating) body=placeholder.replace(amountPart) { it.groupValues[1]+"1" }+body.removePrefix(amountPart)
    val row=parseEntry(body+memo,book)
    val category=(if('@' in body) row.category else book.confirmedCategory(row.memo,row.income) ?: row.category).ifBlank { if(row.item in listOf("Netflix","ChatGPT","Spotify")) "訂閱" else "其他" }
    return Schedule(row.item.ifBlank { category },if(floating) null else row.amount,row.income,category,first.toString(),
        unit,interval,anchor,args.firstOrNull { it.startsWith("end=") }?.drop(4),
        !floating && "manual" !in args,args.firstOrNull { it.startsWith("lead=") }?.drop(5)?.toInt() ?: 1,
        row.note).also { it.validate() }
}

fun futureInput(cmd:String,today:LocalDate):Boolean {
    val first=cmd.substringBefore(' ')
    if(first in listOf("明天","後天") || first.startsWith("每")) return true
    if(!first.matches(planDate) ||
        cmd.substringAfter(' ',"").none(Char::isDigit)) return false
    val p=first.split('/','-').map(String::toInt)
    return LocalDate.of(if(p.size==3) p[0] else today.year,p[p.size-2],p.last())>today
}

fun Book.planList(day:LocalDate,next:Boolean=false):String {
    val upcoming=outstanding(day)
    val labels=finance.plans.mapIndexedNotNull { i,p ->
        if(p.cancelled) return@mapIndexedNotNull null
        val due=upcoming.firstOrNull { it.rule.id==p.id }
        if(next && due==null) return@mapIndexedNotNull null
        val status=when {
            p.paused -> "暫停"
            due==null -> "已完成"
            else -> due.date.toString()+" "+finance.waiting[due.key].orEmpty()
        }
        (due?.date ?: LocalDate.MAX) to "${i+1}  ${p.text()}  $status"
    }
    return (if(next) labels.sortedBy { it.first } else labels).joinToString("\n") { it.second }
        .ifBlank { "尚無項目 · 每月28日 Netflix 320" }
}

fun CashModel.plan(p:Schedule,existing:Schedule?=null) {
    val preview=requireNotNull(book).replacePlan(existing,p,day)
    val rule=preview.finance.plans.first { it.id==(existing?.id ?: p.id) }
    val next=preview.outstanding(day).firstOrNull { it.rule.id==rule.id }
    val detail=p.text()+" · "+p.category+"\n開始 "+p.start+" · "+p.frequency()+(p.end?.let { " · 至 "+it } ?: "")+
        "\n"+(if(p.automatic && p.amount!=null) "自動入帳" else "手動確認")+" · 提前 "+p.lead+" 天"+
        "\n"+(if(rule.paused) "已暫停" else next?.let { "下次 "+it.date } ?: "無後續排程")
    ask("確認排程",detail) {
        change("✓ 已儲存排程") { it.replacePlan(existing,p,day) }
    }
}

fun paymentValue(args:List<String>,rule:Schedule):Long? =
    if(args.size<=3) rule.amount else Calculator(args.drop(3).joinToString(" ")).amount()

fun CashModel.financeCommand(cmd:String, current:Book) {
    val args=cmd.split(SPACES)
    val verb=args[0]
    val action=args.getOrNull(1)
    val f=current.finance
    val now=day
    fun amount(s:String?)=requireNotNull(s?.toLongOrNull()?.takeIf { it in 0..MAX_AMOUNT }) { "請輸入有效金額" }
    fun index(s:String?)=(s?.toIntOrNull() ?: 0)-1
    when(verb) {
        "asset" -> when(action) {
            null -> panel="投資與負債"
            "list" -> log(f.portfolio().summary(current.assets)+"\n初始資產 "+current.settings.opening.money())
            "invest","debt" -> {
                checkInput(args.size>=4,"格式：asset $action 名稱 餘額")
                reviewValue(current,action=="debt",args.drop(2).dropLast(1).joinToString(" "),args.last())
            }
            "values" -> {
                val items=f.valuations.sortedByDescending { it.date }
                log(items.take(50).joinToString("\n") { it.date+" "+it.type+" "+it.name+" "+it.amount.money() }
                    .ifBlank { "尚無估值紀錄" }+if(items.size>50) "\n僅顯示最近 50 筆" else "")
            }
            "history" -> log(f.corrections.joinToString("\n") { it.date+"  "+it.delta.money()+"  "+it.note }.ifBlank { "無校正紀錄" })
            "set" -> {
                val target=amount(args.getOrNull(2))
                ask("校正帳本餘額",current.assets.money()+" → "+target.money()+"\n不列入收支統計") {
                    change("✓ 資產已校正") { it.adjust(target,now,args.drop(3).joinToString(" ")) }
                }
            }
            else -> error="asset invest / debt 名稱 餘額 · asset list / values / history · asset set 金額"
        }
        "refund" -> {
            checkInput(visible,"請先查詢交易")
            val row=requireNotNull(rows.getOrNull(index(action))) { "請指定退款的交易編號" }
            val credit=current.refund(row,Calculator(args.drop(2).joinToString(" ")).amount(),now)
            ask("確認退款",credit.line()+"\n抵銷本月支出") { addCredit(credit) }
        }
        "cutoff" -> {
            checkInput(args.size==2,"格式：cutoff 04:00")
            val clock=LocalTime.parse(requireNotNull(action))
            checkInput(clock.second==0 && clock.nano==0,"格式：cutoff 04:00")
            change("✓ 換日時間 $clock") { it.copy(finance=it.finance.copy(cutoff=clock.toString())) }
        }
        "limit" -> {
            checkInput(args.size==2,"格式：limit 5000")
            val value=amount(action)
            checkInput(value>0,"門檻必須大於零")
            limit(value)
        }
        "budget" -> when(action) {
            null -> panel="每月預算"
            "cat" -> {
                checkInput(args.size>=4,"格式：budget cat 餐飲 5000")
                setCap(args.drop(2).dropLast(1).joinToString(" ").removePrefix("@"),amount(args.last()))
            }
            "goal" -> {
                checkInput(args.size==3,"格式：budget goal 10000")
                setGoal(amount(args.last()))
            }
            "warn" -> {
                val thresholds=args.drop(2).map { it.removeSuffix("%").toInt() }.distinct().sorted()
                checkInput(thresholds.isNotEmpty(),"例：budget warn 70 90 100")
                change("✓ 已設定警告比例") { it.copy(finance=it.finance.copy(thresholds=thresholds)) }
            }
            "set" -> {
                checkInput(args.size==3 || (args.size==4 && args.last()=="next"),"格式：budget set 金額 [next]")
                budget(amount(args.getOrNull(2)),args.getOrNull(3)=="next")
            }
            else -> error="budget set 金額 [next] · budget warn 70 90 100"
        }
        "sub" -> when(action) {
            null,"all","next" -> log(current.planList(day,action=="next"))
            "add" -> plan(schedule(cmd.substringAfter("add "),current,day))
            else -> {
                val rule=requireNotNull(f.plans.getOrNull(index(args.getOrNull(2)))) { "請輸入 sub 顯示的編號" }
                checkInput(action in listOf("pay","edit") || args.size==3,"請檢查排程指令的參數")
                val due=current.outstanding(day).firstOrNull { it.rule.id==rule.id }
                when(action) {
                    "pay","skip" -> {
                        val period=requireNotNull(due) { "沒有待處理項目" }
                        checkInput(action=="skip" || period.date<=day,"尚未到期")
                        val value=paymentValue(args,rule)
                        checkInput(action=="skip" || value!=null,"請輸入金額，例如 sub pay 1 500")
                        ask(if(action=="skip") "跳過本期" else "確認入帳",period.date.toString()+" "+rule.memo.ifBlank { rule.category }+" "+(value?.money()?:"")) {
                            change("✓ 已處理本期") { it.pay(period,value,action=="skip") }
                        }
                    }
                    "pause","resume","rm" -> {
                        checkInput(!rule.cancelled,"排程已取消")
                        checkInput(action!="resume" || rule.paused,"排程已在執行中")
                        checkInput(action!="pause" || !rule.paused,"排程已暫停")
                        ask("變更排程","$action · "+rule.text()+"\n歷史交易將保留") {
                            change("✓ 排程已更新") { b ->
                                checkInput(rule in b.finance.plans,"排程已變更")
                                checkInput(action!="rm" || b.finance.waiting.keys.none { it.startsWith(rule.id+"@") },"請先處理待付款項")
                                val plans=b.finance.plans.map { p ->
                                    if(p.id!=rule.id) p else when(action) {
                                        "pause" -> p.copy(paused=true)
                                        "resume" -> p.copy(paused=false,resumeOn=maxOf(now.toString(),p.resumeOn.orEmpty()))
                                        else -> p.copy(cancelled=true)
                                    }
                                }
                                b.copy(finance=b.finance.copy(plans=plans))
                            }
                        }
                    }
                    "history" -> log(current.entries.filter { it.scheduleKey?.startsWith(rule.id+"@")==true }
                        .joinToString("\n") { it.date+"  "+it.line() }.ifBlank { "尚未入帳" })
                    "edit" -> plan(schedule(args.drop(3).joinToString(" "),current,day),rule)
                    else -> error="sub pay / skip / pause / resume / edit / rm / history 編號"
                }
            }
        }
        else -> plan(schedule(cmd,current,day))
    }
}

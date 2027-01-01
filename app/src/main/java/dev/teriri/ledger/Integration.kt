package dev.teriri.ledger

import androidx.core.content.edit

import android.app.*
import android.appwidget.*
import android.content.*
import android.content.pm.*
import android.graphics.drawable.Icon
import android.os.Bundle
import android.widget.RemoteViews
import androidx.compose.runtime.*
import androidx.compose.material3.*
import java.time.*

fun Context.route(key:String)=Intent(this,MainActivity::class.java).setAction("cash.$key")
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

internal val clockInput = Regex("([01][0-9]|2[0-3]):[0-5][0-9]")
// 到期通知細項標籤只建一次；AndroidPanel 重組不再配置。
private val detailLabels=listOf("隱藏","備註","備註及金額")
// 開關按鈕標籤只建一次；Time 欄按鍵重組不再串接。
private val alwaysLabels=listOf("尚未記帳才提醒","每天提醒")
private val pinLabels=listOf("常駐通知：關","常駐通知：開")
private val reminderLabels=detailLabels.map { "到期通知："+it }
private val amountsLabels=listOf("小工具金額：隱藏","小工具金額：未啟用安全鎖時顯示")
private val againLabels=listOf("快速記帳後：關閉","快速記帳後：繼續")

// Notification channels are immutable once created; register both once per process.
@Volatile private var noticeChannels=false

fun Context.installActions() {
    val shortcuts=getSystemService(ShortcutManager::class.java)
    val actions=linkedMapOf("quick" to "快速記帳","today" to "今日明細","month" to "本月統計","sub" to "定期扣款")
    if(shortcuts.dynamicShortcuts.map { it.id }.toSet()!=actions.keys) runCatching {
        shortcuts.dynamicShortcuts=actions.map { (id,title) ->
            ShortcutInfo.Builder(this,id).setShortLabel(title).setIntent(route(id))
                .setIcon(Icon.createWithResource(this,R.mipmap.ic_launcher)).build()
        }
    }
}

fun CashModel.quick(text:String="") {
    val current=book ?: return
    val raw=text.take(256).trim()
    val row=if(raw.isNotBlank()) runCatching { datedEntry(raw,current,day) }.getOrNull() else null
    startQuick(row ?: Entry("",1,false,"","",raw,LocalDateTime.now().toString(),current.settings.ledgerId,date=day.toString()))
}

fun Context.shortcutIntent(key:String)=PendingIntent.getActivity(this,0,route(key),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

class TerminalWidget:AppWidgetProvider() {
    override fun onUpdate(context:Context,manager:AppWidgetManager,ids:IntArray) {
        val pending=goAsync()
        Thread {
            try {
                if(context.getDatabasePath("cash.db").exists()) {
                    val db=openLedger(context)
                    try { context.drawWidgets(db.load()) } finally { db.close() }
                } else context.drawWidgets(null)
            } finally { pending.finish() }
        }.start()
    }
    override fun onAppWidgetOptionsChanged(context:Context,manager:AppWidgetManager,id:Int,options:Bundle) {
        onUpdate(context,manager,intArrayOf(id))
    }
}

fun Context.drawWidgets(book:Book?) {
    val manager=AppWidgetManager.getInstance(this)
    val ids=manager.getAppWidgetIds(ComponentName(this,TerminalWidget::class.java))
    if(ids.isEmpty()) return
    val day=book?.finance?.today()
    val show=book!=null && privacy.getBoolean("amounts",false) && privacy.getString("mode","off")=="off"
    val sum=if(show) book!!.summary(day!!) else null
    ids.forEach { id ->
        val h=manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)
        val views=RemoteViews(packageName,R.layout.terminal_widget)
        val lines=buildString {
            append(">_ 今日  "+(sum?.today?.money() ?: "•••"))
            if(h>=90) append("\n本月  "+if(sum==null) "•••" else sum.income.money()+" / "+sum.expense.money())
            if(h>=160) append("\n資產  "+(sum?.assets?.money() ?: "•••")+"\n$ cash.sh")
        }
        views.setTextViewText(R.id.overview,lines)
        views.setOnClickPendingIntent(R.id.overview,shortcutIntent("today"))
        views.setOnClickPendingIntent(R.id.quick,shortcutIntent("quick"))
        manager.updateAppWidget(id,views)
    }
}

fun Finance.reminderAt(day:LocalDate,time:LocalTime):LocalDateTime =
    day.plusDays(if(time<LocalTime.parse(cutoff)) 1 else 0).atTime(time)

@Synchronized
fun Context.remind(book:Book) {
    val manager=getSystemService(NotificationManager::class.java)
    val settings=privacy
    val pinNotice=settings.getBoolean("pinNotice",false)
    val time=settings.getString("daily","").orEmpty()
    if(!pinNotice) manager.cancel(5)
    // 未設定任何提醒時直接返回，避免每筆指令都查詢通知狀態。
    if(!pinNotice && time.isBlank()) return
    if(!manager.areNotificationsEnabled()) return
    val now=LocalDateTime.now()
    val ledgerDay=book.finance.today(now)
    val day=ledgerDay.toString()
    val due=time.isNotBlank() && now>=book.finance.reminderAt(ledgerDay,LocalTime.parse(time)) && settings.getString("sent","")!=day &&
        day !in book.finance.noSpend && (settings.getBoolean("always",false) || book.entries.none { it.date==day && !it.recurring })
    fun post(id:Int,title:String,pin:Boolean) {
        val channel=if(pin) "quick" else "daily"
        if(!noticeChannels) {
            manager.createNotificationChannel(NotificationChannel("daily","每日提醒",NotificationManager.IMPORTANCE_DEFAULT))
            manager.createNotificationChannel(NotificationChannel("quick","快速記帳",NotificationManager.IMPORTANCE_LOW))
            noticeChannels=true
        }
        val notice=Notification.Builder(this,channel).setContentTitle("cash.sh · $title")
            .setSmallIcon(android.R.drawable.ic_popup_reminder).setContentIntent(shortcutIntent("quick"))
            .setOnlyAlertOnce(true).setOngoing(pin).setAutoCancel(!pin).build()
        runCatching { manager.notify(id,notice) }.onSuccess { if(!pin) settings.edit { putString("sent",day) } }
    }
    if(due) post(4,"今天記帳了嗎？",false)
    if(pinNotice) post(5,"快速記帳",true)
}

@Composable
fun AndroidPanel(vm:CashModel,permission:()->Unit) {
    val ctx=LocalHost.current
    val p=ctx.privacy
    var time by remember { mutableStateOf(p.getString("daily","").orEmpty()) }
    var pin by remember { mutableStateOf(p.getBoolean("pinNotice",false)) }
    var amounts by remember { mutableStateOf(p.getBoolean("amounts",false)) }
    var always by remember { mutableStateOf(p.getBoolean("always",false)) }
    var again by remember { mutableStateOf(p.getBoolean("again",false)) }
    var detail by remember { mutableIntStateOf(p.getInt("detail",1)) }
    Field("每日提醒 HH:mm（留白停用）",time){time=it}
    Label("背景提醒依系統排程，可能延遲。",muted,13)
    TextButton(onClick={always=!always}) { Text(alwaysLabels[if(always) 1 else 0]) }
    TextButton(onClick={pin=!pin}) { Text(pinLabels[if(pin) 1 else 0]) }
    TextButton(onClick={detail=(detail+1)%3}) { Text(reminderLabels[detail]) }
    TextButton(onClick={amounts=!amounts}) { Text(amountsLabels[if(amounts) 1 else 0]) }
    TextButton(onClick={again=!again}) { Text(againLabels[if(again) 1 else 0]) }
    Button(enabled=time.isEmpty() || time.matches(clockInput),onClick={
        p.edit { putString("daily",time).putBoolean("always",always).putBoolean("pinNotice",pin)
            .putInt("detail",detail).putBoolean("again",again).putBoolean("amounts",amounts) }
        scheduleDaily(ctx)
        vm.panel=""
        if(time.isNotBlank() || pin) permission()
    }) { Text("Save") }
}

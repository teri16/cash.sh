package dev.teriri.ledger

import android.Manifest
import android.app.*
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.work.*
import java.time.YearMonth
import java.util.concurrent.TimeUnit

fun scheduleDaily(context:Context) {
    val manager=WorkManager.getInstance(context)
    val time=context.privacy.getString("daily","").orEmpty()
    if(time.isBlank()) {
        manager.cancelUniqueWork("ledger-daily")
        return
    }
    val now=java.time.ZonedDateTime.now()
    val today=now.toLocalDate().atTime(java.time.LocalTime.parse(time)).atZone(now.zone)
    val next=if(today>now) today else today.plusDays(1)
    val job=PeriodicWorkRequestBuilder<DueWorker>(24,TimeUnit.HOURS)
        .setInitialDelay(java.time.Duration.between(now,next).toMillis(),TimeUnit.MILLISECONDS).build()
    manager.enqueueUniquePeriodicWork("ledger-daily",ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE,job)
}

fun scheduleCheck(context:Context) {
    scheduleDaily(context)
    val job=PeriodicWorkRequestBuilder<DueWorker>(1,TimeUnit.HOURS).build()
    WorkManager.getInstance(context).enqueueUniquePeriodicWork("ledger-due",ExistingPeriodicWorkPolicy.KEEP,job)
}

fun LedgerDb.processDue(context:Context,background:Boolean=false,onLoaded:(Book)->Unit={}):String {
    if(journal().settings()==null) return ""
    val notices=mutableListOf<String>()
    val reminders=mutableListOf<String>()
    val permitted=Build.VERSION.SDK_INT<33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED
    val settledBook=changeFinance { current ->
        val day=current.finance.today()
        val month=YearMonth.from(day).toString()
        val monthly=!background && (day.dayOfMonth==1 || current.finance.lastReport.isNotBlank()) && current.finance.lastReport!=month
        // 無消費標記日期單遍收集，不再 filter＋map＋toSet 三次遍歷。
        val spent:Set<String> =if(current.finance.noSpend.isEmpty()) emptySet() else hashSetOf<String>().apply {
            for(e in current.entries) if(!e.income && !e.recurring) add(e.date)
        }
        val settled=current.copy(finance=current.finance.copy(noSpend=current.finance.noSpend-spent)).settle(day)
        if(monthly) {
            notices.add("── 上月摘要")
            notices.addAll(settled.book.report("stat "+YearMonth.from(day.minusMonths(1)),day).lines)
        }
        if(settled.added.isNotEmpty()) notices.add("✓ 自動入帳 ${settled.added.size} 筆")
        val (next,warnings)=settled.book.alerts(day)
        val notified=next.finance.reminded.toMutableSet()
        next.outstanding(day).forEach { due ->
            val wait=next.finance.waiting[due.key]
            val kind=wait ?: "即將到期"
            if(wait!=null && !background) notices.add("! "+due.rule.memo.ifBlank { due.rule.category }+" · "+kind+" · sub")
            if(permitted && due.rule.lead>=java.time.temporal.ChronoUnit.DAYS.between(day,due.date) &&
                notified.add(due.key+kind)) reminders.add(when(context.privacy.getInt("detail",1)) {
                    0 -> kind
                    2 -> due.rule.text()+" · "+kind
                    else -> due.rule.memo.ifBlank { due.rule.category }+" · "+kind
                })
        }
        if(background && warnings.isNotEmpty()) {
            // Budget alerts only belong in the terminal.
            next.copy(finance=next.finance.copy(warned=current.finance.warned,reminded=notified))
        } else {
            notices.addAll(warnings)
            next.copy(finance=next.finance.copy(reminded=notified,lastReport=if(!background) month else next.finance.lastReport))
        }
    }
    if(reminders.isNotEmpty()) {
        val manager=context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("due","定期收支",NotificationManager.IMPORTANCE_DEFAULT))
        val open=context.shortcutIntent("sub")
        val n=Notification.Builder(context,"due").setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle("cash.sh · 收支提醒").setContentText(reminders.joinToString("、"))
            .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(open).setAutoCancel(true).build()
        runCatching { manager.notify(3,n) }
    }
    onLoaded(settledBook)
    if(background) runCatching { context.drawWidgets(settledBook); context.remind(settledBook) }
    return notices.joinToString("\n")
}

class DueWorker(ctx:Context,params:WorkerParameters):Worker(ctx,params) {
    override fun doWork():Result {
        val ctx=applicationContext
        if(!ctx.getDatabasePath("cash.db").exists()) return Result.success()
        return try {
            val db=openLedger(ctx)
            try { db.processDue(ctx,true); db.snapshot(ctx) } finally { db.close() }
            Result.success()
        } catch (_:Exception) { Result.retry() }
    }
}

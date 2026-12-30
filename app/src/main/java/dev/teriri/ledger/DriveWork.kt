package dev.teriri.ledger

import android.content.Context
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.work.*
import com.google.android.gms.auth.api.identity.*
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.concurrent.TimeUnit

internal val driveScope get()=Scope("https://www.googleapis.com/auth/drive.file")
internal fun driveRequest()=AuthorizationRequest.builder().setRequestedScopes(listOf(driveScope)).build()
internal const val DRIVE_JOB="cash-drive-auto"

@Serializable
internal data class DriveSettings(
    val account:String="",val email:String="",val password:String="",val days:Int=7,val keep:Int=5,
    val success:Long=0,val status:String="",val revision:String="",val failed:Boolean=false
) {
    val enabled get()=password.isNotEmpty() && account.isNotEmpty()
    fun result(message:String,verified:Boolean,now:Long)=copy(status=message,failed=!verified,
        success=if(verified) now else success)
    fun due(now:Long)=enabled && (success==0L || now-success>=days*86400000L)
}

internal fun LedgerDb.cloud()=journal().read("driveSettings")?.let { Json.decodeFromString<DriveSettings>(it) } ?: DriveSettings()
internal fun LedgerDb.saveCloud(value:DriveSettings) {
    require(value.days in 1..365 && value.keep in 1..50)
    journal().write(TerminalRecord("driveSettings",Json.encodeToString(value)))
}
internal fun Context.driveAlert(failed:Boolean) {
    val manager=getSystemService(NotificationManager::class.java)
    if(!failed) { manager.cancel(6); return }
    if(!manager.areNotificationsEnabled()) return
    manager.createNotificationChannel(NotificationChannel("backup","備份異常",NotificationManager.IMPORTANCE_DEFAULT))
    val notice=Notification.Builder(this,"backup").setSmallIcon(android.R.drawable.stat_notify_error)
        .setContentTitle("cash.sh · 雲端備份失敗").setContentText("點選查看 Google Drive 設定")
        .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(shortcutIntent("cloud"))
        .setOnlyAlertOnce(true).setAutoCancel(true).build()
    runCatching { manager.notify(6,notice) }
}

internal fun Context.scheduleDrive(value:DriveSettings) {
    if(!value.enabled || !value.failed) driveAlert(false)
    val manager=WorkManager.getInstance(this)
    if(!value.enabled) { manager.cancelUniqueWork(DRIVE_JOB); return }
    val work=PeriodicWorkRequestBuilder<DriveWorker>(1,TimeUnit.HOURS)
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.MINUTES).build()
    manager.enqueueUniquePeriodicWork(DRIVE_JOB,ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE,work)
}

internal fun shouldRetryDrive(error:Throwable,attempt:Int):Boolean = attempt<3 && when(error) {
    is DriveError -> error.code==408 || error.code==429 || error.code in 500..599
    is java.io.IOException, is java.util.concurrent.TimeoutException -> true
    else -> false
}

internal fun driveMessage(e:Throwable):String=when(e) {
    is DriveLedgerMismatch -> "雲端版本與帳本識別碼不符，已停止還原"
    is DriveVerificationFailed -> "雲端備份驗證失敗，已保留舊版本"
    is BackupTooLarge -> "備份超過容量限制，請檢查檔案大小"
    is Reconnect -> "請重新連結原 Google 帳號"
    is DriveError -> when(e.code) {
        408 -> "Drive 連線逾時"
        429 -> "Drive 請求過於頻繁"
        in 500..599 -> "Drive 服務暫時無法使用（${e.code}）"
        401 -> "授權失效，請重新連結"
        403 -> "請檢查 Drive API、權限或雲端空間"
        404 -> "找不到雲端版本，請重新整理"
        else -> "Drive 連線失敗（${e.code}）"
    }
    is java.io.IOException -> "網路連線失敗，請稍後重試"
    is java.security.GeneralSecurityException -> "密碼或備份內容有誤"
    is IllegalArgumentException -> "請檢查檔案格式、大小及設定"
    else -> "無法完成操作，請確認授權及資料完整性"
}

internal fun Context.clearDriveToken(token:String) {
    runCatching { Identity.getAuthorizationClient(this).clearToken(ClearTokenRequest.builder().setToken(token).build()) }
}

class DriveWorker(ctx:Context,params:WorkerParameters):Worker(ctx,params) {
    override fun doWork():Result {
        val ctx=applicationContext
        if(!ctx.getDatabasePath("cash.db").exists()) return Result.success()
        fun failure():Result {
            if(!isStopped) runCatching { ctx.driveAlert(true) }
            return if(runAttemptCount<3) Result.retry() else Result.success()
        }
        val db=try { openLedger(ctx) } catch(_:Exception){ return failure() }
        try {
            val settings=db.cloud()
            if(!settings.due(System.currentTimeMillis())) return Result.success()
            fun active()=!isStopped && db.cloud().revision==settings.revision && db.cloud().enabled
            fun record(status:String,success:Boolean=false) {
                var notify=false
                db.runInTransaction {
                    if(active()) {
                        db.saveCloud(settings.result(status,success,System.currentTimeMillis()))
                        notify=success || !settings.failed || settings.status!=status
                    }
                }
                if(notify && active()) ctx.driveAlert(!success)
            }
            fun failedAttempt(message:String,retry:Boolean):Result {
                if(isStopped) return Result.success()
                record(message+if(retry) " · 將自動重試（${runAttemptCount+1}/3）" else "")
                return if(retry) Result.retry() else Result.success()
            }
            val token=try {
                val auth=Tasks.await(Identity.getAuthorizationClient(ctx).authorize(driveRequest()),45,TimeUnit.SECONDS)
                if(auth.hasResolution()) null else auth.accessToken
            } catch(_:Exception) {
                return failedAttempt("暫時無法取得 Google 授權",runAttemptCount<3)
            }
            if(token==null) {
                record("請至設定 → Google Drive 重新授權")
                return Result.success()
            }
            try {
                val book=db.runInTransaction<Book> { requireNotNull(db.load()) }
                val clean=DriveApi(token).storeVerified(book,settings.password,settings.account,settings.keep,::active)
                record(if(clean) "自動備份已驗證" else "已驗證，舊版本清理未完成",true)
            } catch(e:Exception) {
                if(e is DriveError && e.code==401) ctx.clearDriveToken(token)
                return failedAttempt(driveMessage(e),shouldRetryDrive(e,runAttemptCount))
            }
            return Result.success()
        } catch(_:Exception) { return failure() }
        finally { db.close() }
    }
}

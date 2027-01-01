package dev.teriri.ledger

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.google.android.gms.auth.api.identity.*
import com.google.android.gms.common.api.ApiException
import kotlinx.coroutines.*
import java.util.UUID

@Composable
fun DrivePanel(vm:CashModel) {
    val host=LocalHost.current
    val scope=rememberCoroutineScope()
    val client=remember(host) { Identity.getAuthorizationClient(host) }
    var settings by remember { mutableStateOf(DriveSettings()) }
    var token by remember { mutableStateOf("") }
    var versions by remember { mutableStateOf<List<CloudFile>>(emptyList()) }
    var password by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var days by remember { mutableStateOf("7") }
    var keep by remember { mutableStateOf("5") }
    var status by remember { mutableStateOf("") }
    var authorizing by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var confirm by remember { mutableStateOf(false) }
    var limit by remember { mutableIntStateOf(10) }
    val ready=!vm.busy && !loading && !authorizing
    val valid=password.length>=8 && password==repeat
    LaunchedEffect(Unit) {
        try {
            settings=vm.driveDb { it.cloud() }
            days=settings.days.toString()
            keep=settings.keep.toString()
        } catch(_:Exception){ vm.error="無法讀取雲端設定" }
        finally { loading=false }
    }
    fun execute(block:suspend ()->Unit) {
        if(vm.busy) return
        vm.busy=true
        vm.error=""
        status=""
        scope.launch {
            try { block() }
            catch(e:CancellationException) { throw e }
            catch(e:Exception) {
                if(e is DriveError && e.code==401) { host.clearDriveToken(token); token="" }
                vm.error=driveMessage(e)
            } finally { vm.busy=false }
        }
    }
    suspend fun save(value:DriveSettings) {
        vm.driveDb { it.saveCloud(value) }
        vm.cloudWarning=value.enabled && value.failed
        settings=value
        host.scheduleDrive(value)
    }
    fun fail(e:Exception) {
        authorizing=false
        vm.error=when((e as? ApiException)?.statusCode) {
            10 -> "請檢查 Google Cloud 的 Android 套件名稱與簽章 SHA-1"
            16 -> "已取消 Google 授權"
            else -> "無法授權，請檢查 Google Play 服務、網路及 OAuth 設定"
        }
    }
    fun connected(auth:AuthorizationResult) {
        authorizing=false
        val access=auth.accessToken
        if(access.isNullOrBlank()) { vm.error="未取得 Drive 授權"; return }
        execute {
            val api=DriveApi(access)
            val user=withContext(Dispatchers.IO){ api.account() }
            val saved=vm.driveDb { it.cloud() }
            if(saved.account.isNotEmpty() && saved.account!=user.first) throw Reconnect()
            settings=saved.copy(account=user.first,email=user.second)
            if(saved.account.isEmpty()) save(settings)
            else if(saved.enabled && saved.failed) host.scheduleDrive(saved)
            token=access
            versions=withContext(Dispatchers.IO){ api.versions() }
            status="已連結 · 共 ${versions.size} 份"
        }
    }
    val notifications=rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
    val consent=rememberLauncherForActivityResult(StartIntentSenderForResult()) { result ->
        authorizing=false
        if(result.resultCode!=Activity.RESULT_OK) vm.error="已取消 Google 授權"
        else try { connected(client.getAuthorizationResultFromIntent(result.data)) } catch(e:Exception){fail(e)}
    }
    Label("雲端備份 · cash.sh",mint)
    Label("只要求存取本 App 建立或由你授予的檔案。連結後不會自行上傳，須另行啟用。",muted,13)
    if(settings.account.isNotBlank()) {
        Label(settings.email)
        // 狀態與驗證時間字串只在雲端設定變動時重建；密碼欄按鍵不再重新格式化。
        val autoLine=remember(settings) { if(settings.enabled) "自動備份 · 每 ${settings.days} 天，保留 ${settings.keep} 份" else "自動備份已關閉" }
        Label(autoLine,blue,14)
        val verifiedLine=remember(settings.success) { if(settings.success>0) "上次驗證 "+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(settings.success)) else null }
        verifiedLine?.let { Label(it,muted,13) }
        if(settings.status.isNotBlank()) Label(settings.status,if(settings.failed) amber else muted,13)
    }
    Button(enabled=ready,onClick={
        if(com.google.android.gms.common.GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(host)!=0) {
            vm.error="需要可用的 Google Play 服務。請先安裝或更新，或使用本地備份。"
            return@Button
        }
        authorizing=true
        vm.error=""
        try {
            client.authorize(driveRequest()).addOnSuccessListener { auth ->
                if(scope.isActive) try {
                    if(auth.hasResolution()) consent.launch(IntentSenderRequest.Builder(requireNotNull(auth.pendingIntent)).build())
                    else connected(auth)
                } catch(e:Exception){ fail(e) }
            }.addOnFailureListener { if(scope.isActive) fail(it) }
              .addOnCanceledListener { authorizing=false }
        } catch(e:Exception){ fail(e) }
    }) { Text(remember(settings.account) { if(settings.account.isBlank()) "連結 Google Drive" else "授權並重新整理" }) }
    if(!ready) LinearProgressIndicator()
    if(vm.error.isNotBlank()) Label(vm.error,coral,13)
    if(status.isNotBlank()) Label(status,mint,14)
    if(settings.enabled) TextButton(enabled=ready,onClick={
        execute { save(settings.copy(password="",failed=false,revision=UUID.randomUUID().toString(),status="已停止自動備份")) }
    }) { Text("停止自動備份") }
    if(settings.account.isNotEmpty()) {
        TextButton(enabled=ready,onClick={confirm=!confirm}) { Text("解除本機連結") }
        if(confirm) {
            Label("將停止背景工作並清除本機雲端密碼。保留雲端檔案，Google 授權可在帳戶中另行撤銷。",coral,13)
            TextButton(enabled=ready,onClick={execute {
                save(DriveSettings())
                if(token.isNotBlank()) host.clearDriveToken(token)
                token=""; versions=emptyList(); password=""; repeat=""; confirm=false
            }}) { Text("確認解除") }
        }
    }
    if(token.isBlank()) return
    Field("雲端備份密碼（至少 8 字元）",password,secret=true){password=it}
    if(vm.book!=null) {
        Field("再次輸入（備份用）",repeat,secret=true){repeat=it}
        Label("檔案一律加密。遺失備份密碼將無法還原。",muted,13)
        Button(enabled=ready && valid,onClick={
            val key=password
            val bound=settings.account
            execute {
                val api=DriveApi(token)
                val book=vm.driveDb { db -> db.runInTransaction<Book> { requireNotNull(db.load()) } }
                withContext(Dispatchers.IO) { api.storeVerified(book,key,bound,null) }
                status="手動備份已上傳並驗證"
                versions=withContext(Dispatchers.IO) { api.versions() }
            }
        }) { Text("立即加密備份") }
        Field("自動備份間隔（1–365 天）",days,true){days=it}
        Field("保留自動版本（1–50 份）",keep,true){keep=it}
        Label("啟用後有網路時安排首次備份。驗證成功後，超出份數的同帳本自動版本會移到垃圾桶。",muted,13)
        Button(enabled=ready && valid && days.toIntOrNull() in 1..365 && keep.toIntOrNull() in 1..50,onClick={
            val value=settings.copy(password=password,days=days.toInt(),keep=keep.toInt(),success=0,failed=false,
                revision=UUID.randomUUID().toString(),status="等待背景備份")
            execute {
                save(value)
                password=""; repeat=""
                if(android.os.Build.VERSION.SDK_INT>=33) notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }) { Text("啟用或更新自動備份") }
    }
    Label("選取版本以解密預覽",blue)
    // 版本列與標籤字串只在版本清單或頁數變動時重建；密碼按鍵不再重新配置。
    val shown=remember(versions,limit) { versions.take(limit).map { it to (if(it.auto) "自動 · " else "手動 · ")+it.name } }
    shown.forEach { (file,label) ->
        TextButton(enabled=ready && password.length>=8,onClick={
            val key=password
            execute {
                vm.restore=withContext(Dispatchers.IO) { DriveApi(token).restoreVerified(file,key) }
                vm.panel="確認覆蓋"
            }
        }) { Text(label) }
    }
    if(limit<versions.size) TextButton(onClick={limit+=10}) { Text("More") }
}

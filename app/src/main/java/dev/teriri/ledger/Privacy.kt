package dev.teriri.ledger

import androidx.core.content.edit

import android.content.Context
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.view.WindowManager
import android.util.Base64
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.security.MessageDigest

val Context.privacy get()=getSharedPreferences("privacy",Context.MODE_PRIVATE)
val LocalHost=staticCompositionLocalOf<MainActivity> { error("缺少主畫面") }

private val pinPattern = Regex("[0-9]{6,12}")
// 逾時選項只建一次；面板重組不再配置。
private val timeoutChips=listOf("Never","0","30","60","300")
// 截圖與多工預覽開關的兩態標籤只建一次；按鍵重組不再串接。
private val secureOn="禁止截圖與最近使用預覽：開"
private val secureOff="禁止截圖與最近使用預覽：關"
private val recentOn="額外隱藏多工預覽：開"
private val recentOff="額外隱藏多工預覽：關"

internal fun hashPin(pin:String,salt:ByteArray):ByteArray {
    val spec=javax.crypto.spec.PBEKeySpec(pin.toCharArray(),salt,600000,256)
    return try { javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
    finally { spec.clearPassword() }
}

fun MainActivity.protect() {
    val flag=WindowManager.LayoutParams.FLAG_SECURE
    if(privacy.getBoolean("secure",false)) window.addFlags(flag) else window.clearFlags(flag)
    if(android.os.Build.VERSION.SDK_INT>=33) setRecentsScreenshotEnabled(!privacy.getBoolean("recent",privacy.getBoolean("secure",false)))
}

@Suppress("DEPRECATION")
fun MainActivity.authenticate(done:()->Unit) {
    BiometricPrompt.Builder(this).setTitle("解鎖 cash.sh").setDeviceCredentialAllowed(true)
        .build().authenticate(CancellationSignal(),mainExecutor,object:BiometricPrompt.AuthenticationCallback(){
            override fun onAuthenticationSucceeded(result:BiometricPrompt.AuthenticationResult) { done() }
            override fun onAuthenticationError(errorCode:Int,errString:CharSequence) {
                android.widget.Toast.makeText(this@authenticate,errString,android.widget.Toast.LENGTH_SHORT).show()
            }
        })
}

@Composable
fun PrivacyPanel(vm:CashModel) {
    val host=LocalHost.current
    val store=host.privacy
    var pin by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    var timeout by remember { mutableIntStateOf(store.getInt("timeout",-1)) }
    var secure by remember { mutableStateOf(store.getBoolean("secure",false)) }
    var recent by remember { mutableStateOf(store.getBoolean("recent",secure)) }
    var busy by remember { mutableStateOf(false) }
    val scope=rememberCoroutineScope()
    fun save(mode:String,key:String="") {
        store.edit { putString("mode",mode).putString("pin",key).putInt("timeout",timeout)
            .putBoolean("secure",secure).putBoolean("recent",recent) }
        host.protect()
        host.drawWidgets(vm.book)
        vm.panel=""
    }
    // 逾時標籤只在逾時變動時重建；PIN 欄按鍵不再重新串接。
    val timeoutLabel=remember(timeout) { "背景自動鎖定 · "+if(timeout<0) "永不" else "$timeout 秒" }
    Label(timeoutLabel)
    Chips(timeoutChips) { timeout=it.toIntOrNull() ?: -1 }
    TextButton(onClick={secure=!secure}) { Text(if(secure) secureOn else secureOff) }
    if(android.os.Build.VERSION.SDK_INT>=33) TextButton(onClick={recent=!recent}) { Text(if(recent) recentOn else recentOff) }
    Label("遺失自訂 PIN 將無法開啟帳本，請先另存加密備份。",coral,13)
    Field("自訂 PIN（6–12 位數）",pin,secret=true){if(!busy) pin=it}
    Field("再次輸入",second,secret=true){if(!busy) second=it}
    Button(enabled=!busy && pin==second && pin.matches(pinPattern),onClick={
        val submitted=pin
        busy=true
        scope.launch(Dispatchers.Main.immediate) {
            val key=withContext(Dispatchers.Default) {
                val salt=ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
                Base64.encodeToString(salt+hashPin(submitted,salt),Base64.NO_WRAP)
            }
            save("pin",key)
        }
    }) { Text("使用 PIN") }
    TextButton(enabled=!busy,onClick={host.authenticate { save("device") }}) { Text("使用生物辨識或裝置密碼") }
    TextButton(enabled=!busy,onClick={save(store.getString("mode","off")!!,store.getString("pin","")!!)}) { Text("保留鎖定方式並儲存") }
    TextButton(enabled=!busy,onClick={save("off")}) { Text("關閉鎖定並儲存") }
}

@Composable
fun Unlock(host:MainActivity) {
    val store=host.privacy
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope=rememberCoroutineScope()
    Column(Modifier.fillMaxSize().systemBarsPadding().padding(24.dp),verticalArrangement=Arrangement.Center) {
        Label(">_ cash.sh · 已鎖定",mint,20)
        if(store.getString("mode","off")=="device") {
            Button(onClick={host.authenticate { host.locked=false }}) { Text("解鎖") }
        } else {
            Field("PIN",pin,secret=true) {if(!busy) pin=it}
            Label(error,coral)
            Button(enabled=!busy,onClick={
                if(store.getLong("until",0)>System.currentTimeMillis()) error="請稍後重試"
                else {
                    val submitted=pin
                    busy=true
                    scope.launch(Dispatchers.Main.immediate) {
                        val key=Base64.decode(store.getString("pin",""),Base64.NO_WRAP)
                        val ok=withContext(Dispatchers.Default) {
                            MessageDigest.isEqual(key.copyOfRange(16,key.size),hashPin(submitted,key.copyOf(16)))
                        }
                        val fails=if(ok) 0 else store.getInt("fails",0)+1
                        store.edit { putInt("fails",fails).putLong("until",if(fails>=5) System.currentTimeMillis()+30000 else 0) }
                        if(ok) host.locked=false else error="PIN 錯誤"
                        pin=""
                        busy=false
                    }
                }
            }) { Text("解鎖") }
        }
    }
}

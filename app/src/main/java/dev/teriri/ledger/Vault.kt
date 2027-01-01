package dev.teriri.ledger

import androidx.core.content.edit

import android.content.Context
import android.util.AtomicFile
import android.provider.DocumentsContract
import androidx.core.net.toUri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.compose.runtime.*
import androidx.compose.material3.*
import kotlinx.coroutines.*

fun Book.merge(other:Book,preferBackup:Boolean,restoreDeleted:Boolean=false):Book {
    require(settings.ledgerId==other.settings.ledgerId) { "僅能合併相同帳本" }
    fun <T,K> combine(local:List<T>,remote:List<T>,id:(T)->K)=
        (if(preferBackup) remote+local else local+remote).distinctBy(id)
    val incoming=if(restoreDeleted) other.entries else other.entries.filterNot {
        it.id in finance.deleted || it.refundOf in finance.deleted
    }
    val records=combine(entries,incoming){it.id}
    val deleted=(finance.deleted+other.finance.deleted)-records.mapTo(hashSetOf()) { it.id }
    val keys=records.mapNotNull { it.scheduleKey }
    require(keys.size==keys.distinct().size) { "同一期有不同交易，請先比對明細" }
    val a=finance
    val b=other.finance
    val done=a.handled+b.handled+keys
    val plans=combine(a.plans,b.plans){it.id}
    val pending=if(preferBackup) a.waiting+b.waiting else b.waiting+a.waiting
    val selected=plans.associateBy { it.id }
    val local=a.plans.associateBy { it.id }
    val remote=other.finance.plans.associateBy { it.id }
    for(key in pending.keys-done) {
        val id=key.substringBefore('@')
        val plan=selected[id]
        require(plan!=null && !plan.cancelled &&
            (key !in a.waiting || local[id]==plan) && (key !in b.waiting || remote[id]==plan)) {
            "待處理款項與排程內容不一致，請先核對兩份帳本"
        }
    }
    return copy(entries=records,aliases=other.aliases+aliases,rules=other.rules+rules,
        finance=a.copy(deleted=deleted,plans=plans,valuations=combine(a.valuations,b.valuations){it.key},
            corrections=combine(a.corrections,b.corrections){it.id},
            noSpend=a.noSpend+b.noSpend,handled=done,waiting=pending-done)).also { it.validate() }
}

private val versionFile=Regex("[0-9]+[.]ledger")
// 分頁按鈕與合併順序只建一次；MergePanel 重組不再配置。
private val pageChips=listOf("Prev","Next")
private val mergeOrder=listOf(false,true)
// 合併面板的切換、採用目標與確認按鈕標籤只建一次；重組不再串接。
private val includeOnLabel="已選擇還原已刪除交易 · 改為排除"
private val includeOffLabel="預設排除 · 改為還原已刪除交易"
private val mergeLabels=listOf("合併 · 交易、定期、估值及校正衝突採用手機","合併 · 交易、定期、估值及校正衝突採用備份")
// 外部資料夾按鈕兩態標籤只建一次。
private val externalLabels=listOf("另存至指定資料夾","變更外部資料夾")

fun Context.versions()=noBackupFilesDir.resolve("versions").listFiles().orEmpty()
    .filter { versionFile.matches(it.name) }.sortedByDescending { it.name }

@Synchronized
fun LedgerDb.snapshot(ctx:Context,force:Boolean=false) {
    val dao=journal()
    val config=runInTransaction<List<String?>> { listOf(dao.read("vaultPassword"),dao.read("vaultDays"),dao.read("vaultKeep"),dao.settings()?.ledgerId) }
    val password=config[0] ?: return
    val now=System.currentTimeMillis()
    val days=config[1]?.toInt() ?: 7
    val keep=config[2]?.toInt() ?: 5
    require(days in 1..365 && keep in 1..50 && password.length>=8)
    val last=dao.read("vaultVerified")?.toLongOrNull()
    if(!force && last!=null && now-last in 0 until days*86400000L &&
        ctx.versions().any { it.name=="$last.ledger" && it.length()>50 }) return
    try {
        createSnapshot(ctx,now,password,config[3],keep)
    } catch(e:Exception) {
        runInTransaction {
            if(dao.read("vaultPassword")==password && dao.settings()?.ledgerId==config[3])
                dao.write(TerminalRecord("vaultFailure",if(e is BackupTooLarge) e.message.orEmpty() else "上次備份失敗，請確認儲存空間並重試"))
        }
        throw e
    }
}

private fun LedgerDb.createSnapshot(ctx:Context,now:Long,password:String,ledger:String?,keep:Int) {
    val dao=journal()
    val book=runInTransaction<Book> {
        check(dao.read("vaultPassword")==password && dao.settings()?.ledgerId==ledger)
        requireNotNull(load())
    }
    val (data,k)=Backup.encrypt(book,password)
    require(data.size<=BACKUP_LIMIT)
    val file=AtomicFile(ctx.noBackupFilesDir.resolve("versions/$now.ledger"))
    val stream=file.startWrite()
    try {
        stream.write(data)
        file.finishWrite(stream)
    } catch(e:Exception) { file.failWrite(stream); throw e }
    try {
        check(Backup.read(file.openRead().use { it.bounded(BACKUP_LIMIT) },k,false)==book)
    } catch(e:Exception) {
        file.delete()
        throw e
    }
    val current=runInTransaction<Boolean> {
        if(dao.read("vaultPassword")!=password || dao.settings()?.ledgerId!=ledger) false else {
            dao.write(TerminalRecord("vaultVerified",now.toString()))
            dao.write(TerminalRecord("vaultFailure",""))
            true
        }
    }
    if(!current) return
    mirror(ctx,data,now,keep)
    ctx.versions().drop(keep).forEach { it.delete() }
}

@Composable
fun VaultPanel(vm:CashModel) {
    val ctx=vm.getApplication<android.app.Application>()
    var password by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var days by remember { mutableStateOf("7") }
    var keep by remember { mutableStateOf("5") }
    var enabled by remember { mutableStateOf(false) }
    var health by remember { mutableStateOf("") }
    // 版本清單與快照標籤只在忙碌狀態切換時重新讀磁；欄位按鍵不再 hit disk 或重新格式化。
    var snapshotLabel by remember { mutableStateOf<String?>(null) }
    var versionLabels by remember { mutableStateOf(emptyList<Pair<java.io.File,String>>()) }
    LaunchedEffect(vm.busy) {
        if(vm.busy) return@LaunchedEffect
        health=vm.vaultHealth()
        val values=vm.vaultSettings()
        enabled=values.first
        days=values.second
        keep=values.third
        val formatter=java.text.DateFormat.getDateTimeInstance()
        val safety=ctx.noBackupFilesDir.resolve("before-restore.ledger")
        snapshotLabel=if(safety.exists()) "上次還原前快照 · "+formatter.format(java.util.Date(safety.lastModified())) else null
        versionLabels=ctx.versions().map { it to formatter.format(java.util.Date(it.lastModified())) }
    }
    var external by remember { mutableStateOf(ctx.privacy.getString("tree",null)) }
    val picker=rememberLauncherForActivityResult(OpenDocumentTree()) { uri ->
        if(uri!=null) try {
            ctx.contentResolver.takePersistableUriPermission(uri,android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            external=uri.toString()
            ctx.privacy.edit { putString("tree",external); remove("mirrorStatus") }
        } catch(_:Exception) { vm.error="無法保留該資料夾的讀寫權限" }
    }
    Label(ctx.privacy.getString("mirrorStatus","").orEmpty(),muted,13)
    TextButton(onClick={picker.launch(null)}) { Text(externalLabels[if(external==null) 0 else 1]) }
    if(external!=null) {
        // 外部資料夾名稱只在 URI 變動時重新解析。
        val externalName=remember(external) { external.orEmpty().toUri().lastPathSegment.orEmpty() }
        Label(externalName,muted,13)
        TextButton(onClick={external=null;ctx.privacy.edit { remove("tree").remove("mirrorStatus") }}) { Text("停止外部備份") }
    }
    Label(if(enabled) "自動備份已啟用" else "自動備份尚未啟用",mint)
    if(enabled) Label(health,muted,13)
    Label("加密版本儲存在 App 內，解除安裝將一併移除。請從設定另存至外部資料夾或 Google Drive。",muted,13)
    Field("備份間隔（天）",days) { days=it }
    Field("保留份數",keep) { keep=it }
    Field("備份密碼（至少 8 字元）",password,secret=true){password=it}
    Field("再次輸入",repeat,secret=true){repeat=it}
    Button(enabled=!vm.busy && days.toIntOrNull() in 1..365 && keep.toIntOrNull() in 1..50 &&
        password.length>=8 && password==repeat,onClick={vm.vault(password,days,keep)}) { Text("啟用並立即備份") }
    if(enabled) TextButton(onClick={vm.vault("",days,keep)},enabled=!vm.busy){Text("停止自動備份")}
    Label("下方版本請用建立時的密碼開啟")
    snapshotLabel?.let { label ->
        TextButton(enabled=!vm.busy && password.length>=8,onClick={vm.localPreview(ctx.noBackupFilesDir.resolve("before-restore.ledger"),password)}) {
            Text(label)
        }
    }
    versionLabels.forEach { (f,label) ->
        TextButton(enabled=!vm.busy && password.length>=8,onClick={vm.localPreview(f,password)}) { Text(label) }
    }
}

@Composable
fun MergePanel(vm:CashModel,remote:Book,safety:String?,valid:Boolean) {
    val local=vm.book ?: return
    if(local.settings.ledgerId!=remote.settings.ledgerId) return
    val index=remember(local){local.entries.associateBy { it.id }}
    val conflicts=remember(remote,local){remote.entries.filter { index.containsKey(it.id) && index[it.id]!=it }}
    val missing=remember(remote,local) { remote.entries.filter { it.id !in index } }
    val removed=remember(remote,local) { missing.filter { it.id in local.finance.deleted || it.refundOf in local.finance.deleted } }
    var include by remember(remote,local) { mutableStateOf(false) }
    var reviewed by remember(remote,local) { mutableStateOf(false) }
    val additions=if(include) missing.size else missing.size-removed.size
    // 摘要與按鈕字串只在清單、開關或頁數變動時重建；開關按鍵重組不再重新串接。
    val removedLabel=remember(removed) { "手機已刪除或相關退款共 ${removed.size} 筆" }
    val additionsLabel=remember(include,missing,removed,conflicts) { "新增 $additions 筆 · 衝突 ${conflicts.size} 筆" }
    Label("合併會保留手機設定並清除復原紀錄。舊版沒有刪除紀錄，請核對備份獨有交易。")
    if(removed.isNotEmpty()) {
        Label(removedLabel,amber)
        TextButton(onClick={ include=!include; reviewed=false }) { Text(if(include) includeOnLabel else includeOffLabel) }
    }
    Label(additionsLabel,mint)
    if(remote.finance.valuations.isNotEmpty()) {
        // 估值比對只在 remote／local 變動時重算，開關切換不再重複掃描。
        val (_,added,changed)=remember(remote,local) {
            val m=local.finance.valuations.associateBy { it.key }
            Triple(m,remote.finance.valuations.count { it.key !in m },
                remote.finance.valuations.filter { it.key in m && m[it.key]!=it })
        }
        val valLabel=remember(added,changed.size) { "估值新增 $added 筆 · 同日衝突 ${changed.size} 筆，餘額採最新日期" }
        Label(valLabel,amber,13)
        // 衝突列字串只在 remote／local 變動時重串接；開關切換不再逐列 money()。
        val valRows=remember(remote,local) {
            val m=local.finance.valuations.associateBy { it.key }
            remote.finance.valuations.filter { it.key in m && m[it.key]!=it }.take(10)
                .map { it.date+" "+it.type+" "+it.name+" 手機 "+m.getValue(it.key).amount.money()+" / 備份 "+it.amount.money() }
        }
        valRows.forEach { Label(it,muted,13) }
    }
    if(additions>0) {
        val preview=remember(include,missing) { if(include) missing else missing-removed.toSet() }
        var page by remember(preview) { mutableIntStateOf(0) }
        // 分頁列與頁碼只在清單或換頁時重建；按鍵重組不再逐列 line()。
        val pageRows=remember(preview,page) { preview.drop(page*10).take(10).map { it.date+" "+it.line() } }
        pageRows.forEach { Label(it,muted,13) }
        if(preview.size>10) {
            val pageLabel=remember(page,preview.size) { "第 ${page+1} / ${(preview.size+9)/10} 頁" }
            Label(pageLabel)
            Chips(pageChips) { page=(page+if(it=="Prev") -1 else 1).coerceIn(0,preview.lastIndex/10) }
        }
        val reviewedLabel=remember(reviewed,additions) { if(reviewed) "✓ 已確認新增 $additions 筆" else "確認新增 $additions 筆交易" }
        TextButton(onClick={ reviewed=!reviewed }) { Text(reviewedLabel) }
    }
    // 衝突列字串只在衝突清單變動時重串接；開關或按鍵重組不再逐列 line()。
    val conflictRows=remember(conflicts,index) { conflicts.take(20).map { "手機 "+index.getValue(it.id).line()+" / 備份 "+it.line() } }
    conflictRows.forEach { Label(it,muted,13) }
    for((i,remoteFirst) in mergeOrder.withIndex()) {
        TextButton(enabled=!vm.busy && valid && (additions==0 || reviewed),onClick={vm.importBook(remoteFirst,safety,include)}) {
            Text(mergeLabels[i])
        }
    }
}

private fun mirror(ctx:Context,data:ByteArray,now:Long,keep:Int) {
    val prefs=ctx.privacy
    val tree=prefs.getString("tree",null)?.toUri() ?: return
    val resolver=ctx.contentResolver
    val result=runCatching {
        val parent=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree))
        val uri=requireNotNull(DocumentsContract.createDocument(resolver,parent,"application/octet-stream","cash-$now.ledger"))
        requireNotNull(resolver.openOutputStream(uri,"wt")).use { it.write(data) }
        requireNotNull(resolver.openInputStream(uri)).use { check(it.matchesBackup(data)) }
        val key="files:$tree"
        val files=listOf(uri.toString())+prefs.getString(key,"").orEmpty().lines().filter { it.isNotBlank() }
        val stale=files.distinct().drop(keep).filterNot { old ->
            runCatching { DocumentsContract.deleteDocument(resolver,old.toUri()) }.getOrDefault(false)
        }
        prefs.edit { putString(key,(files.distinct().take(keep)+stale).joinToString("\n")) }
        stale.isEmpty()
    }
    prefs.edit { putString("mirrorStatus",when(result.getOrNull()) { true -> "外部備份已驗證"; false -> "外部備份已驗證，部分舊版本未清理"; null -> "外部備份失敗，請重新選擇資料夾" }) }
}

fun Context.beforeRestore(book:Book,password:String) {
    require(password.length>=8)
    val (bytes,k)=Backup.encrypt(book,password)
    require(bytes.size<=BACKUP_LIMIT)
    val file=AtomicFile(noBackupFilesDir.resolve("before-restore.ledger"))
    val stream=file.startWrite()
    try {
        stream.write(bytes)
        file.finishWrite(stream)
    } catch(e:Exception) { file.failWrite(stream); throw e }
    check(Backup.read(file.openRead().use { it.bounded(BACKUP_LIMIT) },k,false)==book)
}

internal fun java.io.InputStream.matchesBackup(expected:ByteArray):Boolean {
    val buffer=ByteArray(16384)
    var offset=0
    while(true) {
        val count=read(buffer)
        if(count<0) return offset==expected.size
        if(count==0 || count>expected.size-offset) return false
        for(i in 0 until count) if(buffer[i]!=expected[offset+i]) return false
        offset+=count
    }
}

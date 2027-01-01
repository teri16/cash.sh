package dev.teriri.ledger

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import kotlinx.serialization.json.*

internal const val DRIVE_LIMIT=BACKUP_LIMIT
private val fileId=Regex("[A-Za-z0-9_-]+")
internal data class CloudFile(val id:String,val name:String,val created:String,val owner:String,val auto:Boolean)
internal class DriveError(val code:Int):IOException()
internal class DriveLedgerMismatch:IllegalArgumentException()
internal class DriveVerificationFailed:IllegalStateException()
internal class Reconnect:Exception()

internal interface CloudStore {
    fun account():Pair<String,String>
    fun versions():List<CloudFile>
    fun upload(bytes:ByteArray,ledger:String,auto:Boolean):String
    fun download(id:String):ByteArray
    fun trash(id:String)
}

internal fun CloudStore.restoreVerified(file:CloudFile,password:String):Book {
    val restored=Backup.read(download(file.id),password)
    if(restored.settings.ledgerId!=file.owner) throw DriveLedgerMismatch()
    return restored
}

internal fun CloudStore.storeVerified(book:Book,password:String,accountId:String,keep:Int?,active:()->Boolean={true}):Boolean {
    require(password.length>=8 && (keep==null || keep in 1..50))
    if(accountId.isBlank() || account().first!=accountId) throw Reconnect()
    val (bytes,k)=Backup.encrypt(book,password)
    require(bytes.size<=DRIVE_LIMIT)
    val ledger=book.settings.ledgerId
    check(active())
    val id=upload(bytes,ledger,keep!=null)
    if(id.isBlank() || !bytes.contentEquals(download(id))) throw DriveVerificationFailed()
    if(keep==null) return true
    if(!active()) return false
    // Only rotate old versions after verifying that the uploaded bytes restore the same ledger.
    if(Backup.read(bytes,k,false)!=book) throw DriveVerificationFailed()
    val old=runCatching {
        val files=versions().filter { it.auto && it.owner==ledger }.distinctBy { it.id }
        // 建立時間只解析一次，filter 與 sort 共用同一份時間戳。
        val stamped=files.map { it to java.time.Instant.parse(it.created) }
        val verified=stamped.singleOrNull { it.first.id==id } ?: return false
        val created=verified.second
        stamped.filter { it.second.isBefore(created) }.sortedByDescending { it.second }.map { it.first }.drop(keep-1)
    }.getOrElse { return false }
    for(file in old) {
        if(!active()) return false
        if(runCatching { trash(file.id) }.isFailure) return false
    }
    return true
}

internal fun java.io.InputStream.bounded(max:Int):ByteArray {
    val out=ByteArrayOutputStream()
    val buffer=ByteArray(16384)
    while(true) {
        val n=read(buffer)
        if(n<0) break
        require(n>0) { "無法讀取資料" }
        if(n>max-out.size()) throw BackupTooLarge()
        out.write(buffer,0,n)
    }
    return out.toByteArray()
}

internal class DriveApi(private val token:String):CloudStore {
    private val base="https://www.googleapis.com/drive/v3/"
    private val marker="appProperties has { key='cashSh' and value='v1' }"
    private val folderMime="application/vnd.google-apps.folder"
    private fun encode(value:String)=URLEncoder.encode(value,"UTF-8")
    private fun safe(id:String)=id.also { require(fileId.matches(it)) }
    private fun request(path:String,body:ByteArray?=null,type:String="application/json; charset=UTF-8",
                        patch:Boolean=false,media:Boolean=false,upload:Boolean=false,sessionSize:Int?=null,put:Boolean=false):ByteArray {
        val root=if(upload) "https://www.googleapis.com/upload/drive/v3/" else base
        val http=URL(root+path).openConnection() as HttpsURLConnection
        try {
            http.instanceFollowRedirects=false
            http.connectTimeout=15000
            http.readTimeout=45000
            http.useCaches=false
            http.setRequestProperty("Authorization","Bearer $token")
            if(body!=null) {
                http.doOutput=true
                http.requestMethod=if(put) "PUT" else if(patch) "PATCH" else "POST"
                if(sessionSize!=null) {
                    http.setRequestProperty("X-Upload-Content-Type","application/octet-stream")
                    http.setRequestProperty("X-Upload-Content-Length",sessionSize.toString())
                }
                http.setRequestProperty("Content-Type",type)
                http.setFixedLengthStreamingMode(body.size)
                http.outputStream.use { it.write(body) }
            }
            val code=http.responseCode
            if(code !in 200..299) throw DriveError(code)
            if(sessionSize!=null) {
                val location=requireNotNull(http.getHeaderField("Location"))
                check(location.startsWith(root+"files?"))
                return location.removePrefix(root).toByteArray()
            }
            return http.inputStream.use { it.bounded(if(media) DRIVE_LIMIT else 2*1024*1024) }
        } finally { http.disconnect() }
    }
    private fun json(path:String,body:JsonObject?=null)=Json.parseToJsonElement(
        request(path,body?.toString()?.toByteArray()).decodeToString()).jsonObject
    private fun JsonObject.field(name:String)=getValue(name).jsonPrimitive.content
    override fun account():Pair<String,String> {
        val user=json("about?fields=user(permissionId,emailAddress)")["user"]!!.jsonObject
        return user.field("permissionId") to (user["emailAddress"]?.jsonPrimitive?.content ?: "Google Drive")
    }
    private fun list(filter:String):List<JsonObject> {
        val result=mutableListOf<JsonObject>()
        var page=""
        do {
            val data=json("files?spaces=drive&pageSize=100&orderBy=createdTime%20desc&fields=nextPageToken,incompleteSearch,files(id,name,createdTime,appProperties)&q="+
                encode("trashed=false and 'me' in owners and $marker and $filter")+page)
            check(data["incompleteSearch"]?.jsonPrimitive?.booleanOrNull!=true)
            result.addAll(data.getValue("files").jsonArray.map { it.jsonObject })
            page=data["nextPageToken"]?.jsonPrimitive?.content?.let { "&pageToken="+encode(it) }.orEmpty()
        } while(page.isNotEmpty())
        return result
    }
    private fun folder():String {
        val existing=list("mimeType='$folderMime' and 'root' in parents").firstOrNull()
        return safe((existing ?: json("files?fields=id",buildJsonObject {
            put("name","cash.sh"); put("mimeType",folderMime)
            putJsonObject("appProperties") { put("cashSh","v1") }
        })).field("id"))
    }
    override fun versions()=list("mimeType='application/octet-stream'").map { f ->
        val props=f.getValue("appProperties").jsonObject
        CloudFile(safe(f.field("id")),f.field("name"),f.field("createdTime"),
            props.field("ledger"),props.field("mode")=="auto")
    }
    override fun upload(bytes:ByteArray,ledger:String,auto:Boolean):String {
        val boundary="cash-"+UUID.randomUUID()
        val parent=folder()
        val meta=buildJsonObject {
            put("name","cash-"+java.time.Instant.now().toString().replace(':','-')+".ledger")
            put("mimeType","application/octet-stream")
            putJsonArray("parents"){add(parent)}
            putJsonObject("appProperties") {
                put("cashSh","v1");put("ledger",ledger);put("mode",if(auto) "auto" else "manual")
            }
        }
        if(bytes.size>5*1024*1024) {
            val path=request("files?uploadType=resumable&fields=id",meta.toString().toByteArray(),
                upload=true,sessionSize=bytes.size).decodeToString()
            val result=request(path,bytes,"application/octet-stream",upload=true,put=true)
            return safe(Json.parseToJsonElement(result.decodeToString()).jsonObject.field("id"))
        }
        val head="--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n--$boundary\r\nContent-Type: application/octet-stream\r\n\r\n"
        val data=head.toByteArray()+bytes+"\r\n--$boundary--\r\n".toByteArray()
        val response=request("files?uploadType=multipart&fields=id",data,"multipart/related; boundary=$boundary",upload=true)
        return safe(Json.parseToJsonElement(response.decodeToString()).jsonObject.field("id"))
    }
    override fun download(id:String)=request("files/"+safe(id)+"?alt=media",media=true)
    override fun trash(id:String) {
        request("files/"+safe(id)+"?fields=trashed",buildJsonObject { put("trashed",true) }.toString().toByteArray(),patch=true)
    }
}

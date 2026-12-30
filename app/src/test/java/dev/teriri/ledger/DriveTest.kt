package dev.teriri.ledger

import org.junit.Test
import org.junit.Assert.*
import java.io.ByteArrayInputStream

class DriveTest {
    private val book=Book(Settings(500,null,100))
    private val key=java.util.UUID.randomUUID().toString()
    private val ledger=book.settings.ledgerId
    private inner class Fake:CloudStore {
        var sent:ByteArray?=null
        var damaged=false
        var missingId=false
        val removed=mutableListOf<String>()
        var failCleanup=false
        var listingFailed=false
        var hideNew=false
        var concurrent=false
        override fun account()="owner" to "me"
        override fun versions():List<CloudFile> {
            check(!listingFailed)
            return (1..6).map {
            CloudFile("v$it","name","2026-01-0${it}T00:00:00Z",ledger,true)
        }+listOf(CloudFile("manual","name","2025-01-01T00:00:00Z",ledger,false),
            CloudFile("foreign","name","2025-01-01T00:00:00Z","other",true),
            CloudFile("new","name","2026-02-01T00:00:00Z",ledger,true)).filterNot { hideNew && it.id=="new" }+
            if(concurrent) listOf(CloudFile("newer","other device","2026-02-02T00:00:00Z",ledger,true)) else emptyList()
        }
        override fun upload(bytes:ByteArray,ledger:String,auto:Boolean):String {
            sent=bytes
            return if(missingId) "" else "new"
        }
        override fun download(id:String)=if(damaged) byteArrayOf() else sent!!
        override fun trash(id:String) { check(!failCleanup); removed.add(id) }
    }
    @Test fun defaultsAndTiming() {
        val off=DriveSettings()
        assertFalse(off.due(Long.MAX_VALUE))
        val on=off.copy(account="owner",password=key,success=1)
        assertEquals(5,on.keep)
        assertFalse(on.due(604800000))
        assertTrue(on.due(604800001))
        assertTrue(on.copy(success=0).due(1))
    }
    @Test fun wrongAccountNeverUploads() {
        val cloud=Fake()
        assertTrue(runCatching { cloud.storeVerified(book,key,"other",1) }.exceptionOrNull() is Reconnect)
        assertNull(cloud.sent)
    }
    @Test fun rotateOnlyVerifiedAutomaticSameLedger() {
        val cloud=Fake()
        assertTrue(cloud.storeVerified(book,key,"owner",5))
        assertEquals(listOf("v2","v1"),cloud.removed)
        assertEquals(book,Backup.read(cloud.sent!!,key))
    }
    @Test fun manualNeverRotates() {
        val cloud=Fake()
        cloud.storeVerified(book,key,"owner",null)
        assertTrue(cloud.removed.isEmpty())
    }
    @Test fun missingUploadIdPreservesVersions() {
        val cloud=Fake().apply { missingId=true }
        assertThrows(DriveVerificationFailed::class.java) { cloud.storeVerified(book,key,"owner",1) }
        assertTrue(cloud.removed.isEmpty())
    }
    @Test fun corruptedUploadPreservesVersions() {
        val cloud=Fake().apply { damaged=true }
        assertTrue(runCatching { cloud.storeVerified(book,key,"owner",1) }.isFailure)
        assertTrue(cloud.removed.isEmpty())
    }
    @Test fun cancelledJobNeverRotates() {
        val cloud=Fake()
        var active=true
        assertFalse(cloud.storeVerified(book,key,"owner",1) { active.also { active=false } })
        assertTrue(cloud.removed.isEmpty())
    }
    @Test fun cleanupFailureKeepsValidBackup() {
        val cloud=Fake().apply { failCleanup=true }
        assertFalse(cloud.storeVerified(book,key,"owner",1))
        assertEquals(book,Backup.read(cloud.sent!!,key))
    }
    @Test fun cleanupNeverTrashesNewerDeviceUpload() {
        val cloud=Fake().apply { concurrent=true }
        assertTrue(cloud.storeVerified(book,key,"owner",1))
        assertEquals(6,cloud.removed.size)
        assertFalse("newer" in cloud.removed)
    }
    @Test fun incompleteListingSkipsCleanup() {
        for(cloud in listOf(Fake().apply { listingFailed=true },Fake().apply { hideNew=true })) {
            assertFalse(cloud.storeVerified(book,key,"owner",1))
            assertTrue(cloud.removed.isEmpty())
        }
    }
    @Test fun sizeLimit() {
        assertEquals(10,ByteArrayInputStream(ByteArray(10)).bounded(10).size)
        assertTrue(runCatching { ByteArrayInputStream(ByteArray(11)).bounded(10) }.isFailure)
    }
    @Test fun restoreChecksCloudMetadataAndIntegrity() {
        val cloud=Fake()
        cloud.storeVerified(book,key,"owner",null)
        val file=cloud.versions().single { it.id=="new" }
        assertEquals(book,cloud.restoreVerified(file,key))
        assertTrue(runCatching { cloud.restoreVerified(file.copy(owner="different"),key) }.isFailure)
        assertTrue(runCatching { cloud.restoreVerified(file,java.util.UUID.randomUUID().toString()) }.isFailure)
        cloud.damaged=true
        assertTrue(runCatching { cloud.restoreVerified(file,key) }.isFailure)
    }
    @Test fun retriesAreBoundedAndSkipPermanentErrors() {
        for(error in listOf(DriveError(408),DriveError(429),DriveError(503),java.io.IOException())) {
            assertTrue(shouldRetryDrive(error,0))
            assertTrue(shouldRetryDrive(error,2))
            assertFalse(shouldRetryDrive(error,3))
        }
        for(code in listOf(400,401,403,404)) assertFalse(shouldRetryDrive(DriveError(code),0))
        assertFalse(shouldRetryDrive(DriveVerificationFailed(),0))
    }
    @Test fun failureMessagesIdentifyRecoveryAction() {
        assertTrue("停止還原" in driveMessage(DriveLedgerMismatch()))
        assertTrue("保留舊版本" in driveMessage(DriveVerificationFailed()))
        assertTrue("重新連結" in driveMessage(DriveError(401)))
    }
}

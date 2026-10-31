package io.github.meiyongai.qai.data.conversation

import android.content.ContentValues
import io.github.meiyongai.qai.data.memory.MemoryDatabase
import io.github.meiyongai.qai.domain.Endpoint
import io.github.meiyongai.qai.domain.SessionKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.security.MessageDigest

/** Owned files survive QQ cache eviction. Keys include account, chat and content identity. */
class MediaLibrary(private val database: MemoryDatabase, private val root: File) {
    private val mutex = Mutex()
    suspend fun resolve(key: SessionKey, identity: String, load: suspend () -> String): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            val db=database.writableDatabase
            val path=db.rawQuery("SELECT path FROM qai_media WHERE session_id=? AND identity=?",arrayOf(key.storageId,identity)).use {
                if(it.moveToFirst()) it.getString(0) else null
            }
            if(path != null && File(path).let { it.isFile && it.length()>0 }) return@withLock path
            val source=File(load())
            currentCoroutineContext().ensureActive()
            check(source.isFile && source.length()>0) { "QQ 图片文件不可读取" }
            val directory=File(root,digest(key.storageId))
            check(directory.isDirectory || directory.mkdirs()) { "无法创建 QAI 图片资料目录" }
            val destination=File(directory,digest(identity))
            val temp=File.createTempFile("media-",".part",directory)
            try {
                source.inputStream().use { input -> temp.outputStream().use { output -> input.copyTo(output) } }
                check(temp.length()>0 && temp.renameTo(destination)) { "无法保存 QAI 图片资料" }
                check(db.insertWithOnConflict("qai_media",null,ContentValues().apply {
                    put("session_id",key.storageId); put("identity",identity); put("path",destination.absolutePath)
                },android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE) != -1L) { "图片已读取，但资料索引保存失败" }
                destination.absolutePath
            } finally { temp.delete() }
        }
    }
    suspend fun caption(key: SessionKey, identity: String, endpoint: Endpoint, describe: suspend () -> String): String = withContext(Dispatchers.IO) {
        val model=digest(endpoint.baseUrl.trimEnd('/')+"/"+endpoint.model)
        val db=database.writableDatabase
        db.rawQuery("SELECT caption FROM qai_captions WHERE session_id=? AND identity=? AND model=?",arrayOf(key.storageId,identity,model)).use {
            if(it.moveToFirst()) return@withContext it.getString(0)
        }
        val result=describe().also { check(it.isNotBlank()) { "视觉接口返回空描述" } }
        currentCoroutineContext().ensureActive()
        check(db.insertWithOnConflict("qai_captions",null,ContentValues().apply {
            put("session_id",key.storageId); put("identity",identity); put("model",model); put("caption",result)
        },android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE) != -1L) { "图片描述索引保存失败" }
        result
    }
    private fun digest(value: String)=MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
}

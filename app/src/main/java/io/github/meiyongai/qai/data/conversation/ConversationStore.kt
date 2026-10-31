package io.github.meiyongai.qai.data.conversation

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import io.github.meiyongai.qai.data.memory.MemoryDatabase
import io.github.meiyongai.qai.domain.HistoryPolicy
import io.github.meiyongai.qai.domain.SessionKey
import io.github.meiyongai.qai.domain.TextRelevance
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** A detached native record, never an AIO view, Activity, or mutable QQ object. */
data class RecordedMessage(val id: Long, val sequence: Long, val time: Long, val senderId: String,
    val text: String, val payload: String, val flags: Int) {
    init { require(id != 0L && payload.isNotBlank()) }
}

data class TimelineWindow(val recent: List<RecordedMessage>, val recalled: List<RecordedMessage>,
    val revision: Long, val observedCount: Int, val state: String?)

/** Observed chat traffic is independent of the confirmed QAI reply memory. */
class ConversationStore(private val database: MemoryDatabase) {
    suspend fun upsert(key: SessionKey, title: String, messages: List<RecordedMessage>) = withContext(Dispatchers.IO) {
        transaction { db ->
            db.execSQL("INSERT OR IGNORE INTO qai_conversations(id,title,type,observed_at) VALUES(?,?,?,?)",
                arrayOf<Any>(key.storageId, title, if(key.chatType==2) "GROUP" else "FRIEND", System.currentTimeMillis()))
            var changed = false
            for (message in messages.distinctBy { it.id }) {
                val previous = db.rawQuery("SELECT payload,recalled FROM qai_messages WHERE session_id=? AND msg_id=?",
                    arrayOf(key.storageId, message.id.toString())).use { c ->
                    if (c.moveToFirst()) c.getString(0) to c.getInt(1) else null
                }
                // A late refresh must never resurrect a recalled message.
                if (previous?.second == 1) continue
                val payload=JSONObject(message.payload)
                if(previous != null) {
                    val old=JSONObject(previous.first)
                    listOf("media","reply_record").forEach { field ->
                        if(!payload.has(field) && old.has(field)) payload.put(field,old.get(field))
                    }
                }
                val serialized=payload.toString()
                if(previous?.first == serialized) continue
                val values = ContentValues().apply {
                    put("session_id", key.storageId); put("msg_id", message.id); put("seq", message.sequence)
                    put("time", message.time); put("sender_id", message.senderId); put("text", message.text)
                    put("payload", serialized); put("flags", message.flags)
                }
                if (previous == null) db.insertOrThrow("qai_messages", null, values)
                else db.update("qai_messages", values, "session_id=? AND msg_id=?", arrayOf(key.storageId,message.id.toString()))
                db.delete("qai_message_terms", "session_id=? AND msg_id=?", arrayOf(key.storageId,message.id.toString()))
                TextRelevance.terms(message.text).forEach { term ->
                    db.insertOrThrow("qai_message_terms", null, ContentValues().apply {
                        put("session_id",key.storageId); put("msg_id",message.id); put("term",term)
                    })
                }
                changed = true
            }
            db.execSQL("UPDATE qai_conversations SET title=CASE WHEN ?<>? THEN ? ELSE title END,observed_at=?,revision=revision+? WHERE id=?",
                arrayOf<Any>(title,key.peer,title,System.currentTimeMillis(),if (changed) 1 else 0,key.storageId))
        }
    }

    suspend fun recall(key: SessionKey, id: Long) = withContext(Dispatchers.IO) {
        transaction { db ->
            db.execSQL("INSERT OR IGNORE INTO qai_conversations(id,title,type,observed_at) VALUES(?,?,?,?)",
                arrayOf<Any>(key.storageId,key.peer,if(key.chatType==2) "GROUP" else "FRIEND",System.currentTimeMillis()))
            // Tombstones also cover recalls delivered before their original message.
            db.execSQL("INSERT OR IGNORE INTO qai_messages VALUES(?,?,0,0,'','','',0,1)", arrayOf<Any>(key.storageId,id))
            db.execSQL("UPDATE qai_messages SET payload='',text='',recalled=1 WHERE session_id=? AND msg_id=?",arrayOf<Any>(key.storageId,id))
            db.delete("qai_message_terms","session_id=? AND msg_id=?",arrayOf(key.storageId,id.toString()))
            db.delete("qai_forward_records","session_id=? AND root_id=?",arrayOf(key.storageId,id.toString()))
            db.execSQL("UPDATE qai_conversations SET revision=revision+1 WHERE id=?",arrayOf(key.storageId))
        }
    }
    suspend fun isRecalled(key: SessionKey, id: Long): Boolean = withContext(Dispatchers.IO) {
        database.readableDatabase.rawQuery("SELECT recalled FROM qai_messages WHERE session_id=? AND msg_id=?",arrayOf(key.storageId,id.toString())).use {
            it.moveToFirst() && it.getInt(0)==1
        }
    }
    suspend fun forward(key: SessionKey, rootId: Long, parentId: Long, load: suspend () -> String): String = withContext(Dispatchers.IO) {
        val db=database.writableDatabase
        val args=arrayOf(key.storageId,rootId.toString(),parentId.toString())
        db.rawQuery("SELECT payload FROM qai_forward_records WHERE session_id=? AND root_id=? AND parent_id=?",args).use {
            if(it.moveToFirst()) return@withContext it.getString(0)
        }
        val payload=load()
        check(!isRecalled(key,rootId)) { "合并转发消息已撤回" }
        check(db.insertWithOnConflict("qai_forward_records",null,ContentValues().apply {
            put("session_id",key.storageId); put("root_id",rootId); put("parent_id",parentId); put("payload",payload)
        },SQLiteDatabase.CONFLICT_REPLACE) != -1L) { "合并转发正文索引保存失败" }
        payload
    }

    suspend fun find(key: SessionKey, ids: List<Long> = emptyList(), sequence: Long? = null): List<RecordedMessage> = withContext(Dispatchers.IO) {
        if (ids.isEmpty() && sequence == null) return@withContext emptyList()
        val clause = if (sequence != null) "seq=?" else "msg_id IN (" + ids.joinToString(",") { "?" } + ")"
        val args = listOf(key.storageId) + (sequence?.let { listOf(it.toString()) } ?: ids.map(Long::toString))
        query(database.readableDatabase,"SELECT m.* FROM qai_messages m WHERE session_id=? AND recalled=0 AND ("+clause+")",args)
    }

    suspend fun window(key: SessionKey, target: RecordedMessage, policy: HistoryPolicy): TimelineWindow = withContext(Dispatchers.IO) {
        transaction { db ->
            val mask = (if (policy.excludeImages) 1 else 0) or (if (policy.excludeVoice) 2 else 0) or
                (if (policy.excludeCards) 4 else 0) or (if (policy.excludeEmoji) 8 else 0)
            val before = "m.session_id=? AND m.recalled=0 AND m.msg_id<>? AND (m.flags & ?)=0 AND (m.time<? OR (m.time=? AND m.seq<=?))"
            val args = listOf(key.storageId,target.id.toString(),mask.toString(),target.time.toString(),target.time.toString(),target.sequence.toString())
            val recent = query(db,"SELECT m.* FROM qai_messages m WHERE "+before+" ORDER BY m.time DESC,m.seq DESC,m.msg_id DESC LIMIT ?",args+policy.count.toString()).asReversed()
            val terms = TextRelevance.terms(target.text).take(96)
            val recalled = if (terms.isEmpty() || policy.count == 0) emptyList() else query(db,
                "SELECT m.* FROM qai_messages m JOIN qai_message_terms t ON m.session_id=t.session_id AND m.msg_id=t.msg_id WHERE "+before+
                    " AND t.term IN ("+terms.joinToString(",") { "?" }+") GROUP BY m.session_id,m.msg_id ORDER BY COUNT(*) DESC,m.time DESC,m.seq DESC LIMIT ?",
                args+terms+(policy.count+recent.size).toString()).filterNot { old -> recent.any { it.id == old.id } }.take(policy.count).sortedWith(compareBy<RecordedMessage> { it.time }.thenBy { it.sequence })
            val revision = db.rawQuery("SELECT revision FROM qai_conversations WHERE id=?",arrayOf(key.storageId)).use { if(it.moveToFirst()) it.getLong(0) else 0L }
            val count = db.rawQuery("SELECT COUNT(*) FROM qai_messages WHERE session_id=? AND recalled=0",arrayOf(key.storageId)).use { it.moveToFirst(); it.getInt(0) }
            val state = db.rawQuery("SELECT s.state FROM qai_context_state s JOIN qai_messages m ON m.session_id=s.session_id AND m.msg_id=s.target_id WHERE s.session_id=? AND m.recalled=0 AND (m.time<? OR (m.time=? AND m.seq<=?))",
                arrayOf(key.storageId,target.time.toString(),target.time.toString(),target.sequence.toString())).use { if(it.moveToFirst()) it.getString(0) else null }
            // Resolve the previous state's sources back to original records; prose alone is not evidence.
            val sourceIds=state?.let { JSONObject(it).getJSONArray("facts") }?.let { facts ->
                (0 until facts.length()).flatMap { index ->
                    val ids=facts.getJSONObject(index).getJSONArray("source_ids")
                    (0 until ids.length()).map { ids.getString(it) }
                }.distinct()
            }.orEmpty().take(96)
            val stateSources=if(sourceIds.isEmpty() || policy.count==0) emptyList() else query(db,
                "SELECT m.* FROM qai_messages m WHERE "+before+" AND m.msg_id IN ("+sourceIds.joinToString(",") { "?" }+") ORDER BY m.time,m.seq",args+sourceIds)
            val background=(recalled+stateSources).distinctBy { it.id }.filterNot { item -> recent.any { it.id==item.id } }
            TimelineWindow(recent,background,revision,count,state)
        }
    }

    suspend fun saveState(key: SessionKey, revision: Long, targetId: Long, state: String) = withContext(Dispatchers.IO) {
        transaction { db ->
            db.execSQL("INSERT OR REPLACE INTO qai_context_state SELECT id,revision,?,? FROM qai_conversations WHERE id=? AND revision=?",
                arrayOf<Any>(targetId,state,key.storageId,revision))
        }
    }

    private fun query(db: SQLiteDatabase, sql: String, args: List<String>): List<RecordedMessage> = db.rawQuery(sql,args.toTypedArray()).use { c ->
        buildList { while(c.moveToNext()) add(RecordedMessage(c.getLong(c.getColumnIndexOrThrow("msg_id")),c.getLong(c.getColumnIndexOrThrow("seq")),
            c.getLong(c.getColumnIndexOrThrow("time")),c.getString(c.getColumnIndexOrThrow("sender_id")),c.getString(c.getColumnIndexOrThrow("text")),
            c.getString(c.getColumnIndexOrThrow("payload")),c.getInt(c.getColumnIndexOrThrow("flags")))) }
    }
    private fun <T> transaction(block: (SQLiteDatabase) -> T): T {
        val db=database.writableDatabase
        db.beginTransaction()
        return try { block(db).also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
    }
}

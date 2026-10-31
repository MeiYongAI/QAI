package io.github.meiyongai.qai.data.memory

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import io.github.meiyongai.qai.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.util.UUID

data class SessionMemory(val sessionId: String, val sessionTitle: String, val sessionType: String,
    val summary: String, val turns: List<MemoryTurn>, val updatedAt: Long, val observedMessages: Int = 0)
data class SessionMemorySummaryItem(val sessionId: String, val sessionTitle: String, val sessionType: String,
    val summary: String, val turnCount: Int, val updatedAt: Long, val observedMessages: Int = 0)

/** v1 rows have no account identity. Preserve them for inspection/deletion, never attach them to a current account. */
class MemoryDatabase(context: Context) : SQLiteOpenHelper(context.applicationContext, "qai_session_memory.db", null, 3) {
    override fun onConfigure(db: SQLiteDatabase) { db.setForeignKeyConstraintsEnabled(true) }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE session_memory(session_id TEXT PRIMARY KEY, session_title TEXT, session_type TEXT, summary TEXT, history_json TEXT, updated_at INTEGER)")
        createCurrent(db)
        createConversationStore(db)
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion in 1..2 && newVersion == 3) { "不支持的记忆数据库迁移: $oldVersion -> $newVersion" }
        if (oldVersion < 2) createCurrent(db)
        createConversationStore(db)
    }
    private fun createCurrent(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE qai_sessions(id TEXT PRIMARY KEY, title TEXT NOT NULL, type TEXT NOT NULL, revision TEXT NOT NULL, summary TEXT NOT NULL, updated_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE qai_turns(id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL REFERENCES qai_sessions(id) ON DELETE CASCADE, prompt TEXT NOT NULL, reply TEXT NOT NULL, created_at INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX qai_turn_session ON qai_turns(session_id, id)")
    }
    private fun createConversationStore(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE qai_conversations(id TEXT PRIMARY KEY, title TEXT NOT NULL, type TEXT NOT NULL, revision INTEGER NOT NULL DEFAULT 0, observed_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE qai_messages(session_id TEXT NOT NULL REFERENCES qai_conversations(id) ON DELETE CASCADE, msg_id INTEGER NOT NULL, seq INTEGER NOT NULL, time INTEGER NOT NULL, sender_id TEXT NOT NULL, text TEXT NOT NULL, payload TEXT NOT NULL, flags INTEGER NOT NULL, recalled INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(session_id,msg_id))")
        db.execSQL("CREATE INDEX qai_message_order ON qai_messages(session_id,time,seq)")
        db.execSQL("CREATE TABLE qai_message_terms(session_id TEXT NOT NULL, msg_id INTEGER NOT NULL, term TEXT NOT NULL, PRIMARY KEY(session_id,msg_id,term), FOREIGN KEY(session_id,msg_id) REFERENCES qai_messages(session_id,msg_id) ON DELETE CASCADE)")
        db.execSQL("CREATE INDEX qai_term_lookup ON qai_message_terms(session_id,term,msg_id)")
        db.execSQL("CREATE TABLE qai_media(session_id TEXT NOT NULL REFERENCES qai_conversations(id) ON DELETE CASCADE, identity TEXT NOT NULL, path TEXT NOT NULL, PRIMARY KEY(session_id,identity))")
        db.execSQL("CREATE TABLE qai_captions(session_id TEXT NOT NULL REFERENCES qai_conversations(id) ON DELETE CASCADE, identity TEXT NOT NULL, model TEXT NOT NULL, caption TEXT NOT NULL, PRIMARY KEY(session_id,identity,model))")
        db.execSQL("CREATE TABLE qai_context_state(session_id TEXT PRIMARY KEY REFERENCES qai_conversations(id) ON DELETE CASCADE, revision INTEGER NOT NULL, target_id INTEGER NOT NULL, state TEXT NOT NULL)")
        db.execSQL("CREATE TABLE qai_forward_records(session_id TEXT NOT NULL REFERENCES qai_conversations(id) ON DELETE CASCADE, root_id INTEGER NOT NULL, parent_id INTEGER NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(session_id,root_id,parent_id))")
    }
}

class SqliteMemoryRepository(private val database: MemoryDatabase) : MemoryRepository {
    override suspend fun read(key: SessionKey): MemorySnapshot? = withContext(Dispatchers.IO) {
        val db = database.readableDatabase
        db.beginTransaction()
        try {
            val result = db.rawQuery("SELECT revision, summary FROM qai_sessions WHERE id=?", arrayOf(key.storageId)).use { c ->
                if (!c.moveToFirst()) null else MemorySnapshot(key.storageId, c.getString(0), c.getString(1), turns(db, key.storageId))
            }
            db.setTransactionSuccessful(); result
        } finally { db.endTransaction() }
    }

    override suspend fun append(conversation: Conversation, prompt: String, reply: String) = withContext(Dispatchers.IO) {
        require(prompt.isNotBlank() && reply.isNotBlank())
        val db = database.writableDatabase
        db.beginTransaction()
        try {
            val id = conversation.key.storageId
            val now = System.currentTimeMillis()
            db.execSQL("INSERT OR IGNORE INTO qai_sessions VALUES(?,?,?,?,?,?)", arrayOf<Any>(id, conversation.title,
                if (conversation.key.chatType == 2) "GROUP" else "FRIEND", UUID.randomUUID().toString(), "", now))
            db.execSQL("UPDATE qai_sessions SET title=?, updated_at=? WHERE id=?", arrayOf<Any>(conversation.title, now, id))
            db.insertOrThrow("qai_turns", null, ContentValues().apply {
                put("session_id", id); put("prompt", prompt); put("reply", reply); put("created_at", now / 1000)
            })
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    override suspend fun compact(snapshot: MemorySnapshot, throughId: Long, summary: String): Boolean = withContext(Dispatchers.IO) {
        require(summary.isNotBlank() && snapshot.turns.any { it.id == throughId })
        val db = database.writableDatabase
        db.beginTransaction()
        try {
            val changed = db.update("qai_sessions", ContentValues().apply {
                put("summary", summary); put("revision", UUID.randomUUID().toString()); put("updated_at", System.currentTimeMillis())
            }, "id=? AND revision=?", arrayOf(snapshot.sessionId, snapshot.revision))
            if (changed == 1) db.delete("qai_turns", "session_id=? AND id<=?", arrayOf(snapshot.sessionId, throughId.toString()))
            db.setTransactionSuccessful()
            changed == 1
        } finally { db.endTransaction() }
    }

    companion object {
        fun turns(db: SQLiteDatabase, id: String): List<MemoryTurn> = db.rawQuery(
            "SELECT id,prompt,reply,created_at FROM qai_turns WHERE session_id=? ORDER BY id", arrayOf(id)).use { c ->
            buildList { while(c.moveToNext()) add(MemoryTurn(c.getLong(0),c.getString(1),c.getString(2),c.getLong(3))) }
        }
    }
}

/** Settings management queries; callers dispatch these operations to IO. */
object SessionMemoryManager {
    const val SCENE_GROUP = "GROUP"
    const val SCENE_FRIEND = "FRIEND"
    @Volatile private var database: MemoryDatabase? = null
    private val clearListeners=java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    fun onCleared(listener: () -> Unit): AutoCloseable {
        clearListeners += listener
        return AutoCloseable { clearListeners -= listener }
    }
    fun database(context: Context): MemoryDatabase = database ?: synchronized(this) {
        database ?: MemoryDatabase(context).also { database = it }
    }
    fun getAllSessions(context: Context): List<SessionMemorySummaryItem> {
        val db = database(context).readableDatabase
        val result = mutableListOf<SessionMemorySummaryItem>()
        db.rawQuery("SELECT s.id,s.title,s.type,s.summary,s.updated_at,COUNT(t.id) FROM qai_sessions s LEFT JOIN qai_turns t ON s.id=t.session_id GROUP BY s.id ORDER BY s.updated_at DESC", null).use { c ->
            while(c.moveToNext()) result.add(SessionMemorySummaryItem(c.getString(0),c.getString(1),c.getString(2),c.getString(3),c.getInt(5),c.getLong(4)))
        }
        db.rawQuery("SELECT c.id,c.title,c.type,c.observed_at,COUNT(m.msg_id) FROM qai_conversations c LEFT JOIN qai_messages m ON c.id=m.session_id AND m.recalled=0 GROUP BY c.id",null).use { c ->
            while(c.moveToNext()) {
                val index=result.indexOfFirst { it.sessionId==c.getString(0) }
                if(index>=0) result[index]=result[index].copy(observedMessages=c.getInt(4))
                else result.add(SessionMemorySummaryItem(c.getString(0),c.getString(1),c.getString(2),"",0,c.getLong(3),c.getInt(4)))
            }
        }
        db.rawQuery("SELECT session_id,session_title,session_type,summary,history_json,updated_at FROM session_memory",null).use { c ->
            while(c.moveToNext()) result.add(SessionMemorySummaryItem("legacy:"+c.getString(0),"[旧版未归属] "+c.getString(1),c.getString(2),c.getString(3),JSONArray(c.getString(4)).length(),c.getLong(5)))
        }
        return result.sortedByDescending { it.updatedAt }
    }
    fun getSession(context: Context, id: String): SessionMemory? {
        val db = database(context).readableDatabase
        if (id.startsWith("legacy:")) return db.rawQuery("SELECT session_title,session_type,summary,history_json,updated_at FROM session_memory WHERE session_id=?",arrayOf(id.removePrefix("legacy:"))).use { c ->
            if (!c.moveToFirst()) null else {
                val array = JSONArray(c.getString(3))
                val turns = (0 until array.length()).map { index -> val t=array.getJSONObject(index)
                    MemoryTurn(index.toLong(),t.getString("user"),t.getString("assistant"),t.getLong("time")) }
                SessionMemory(id,"[旧版未归属] "+c.getString(0),c.getString(1),c.getString(2),turns,c.getLong(4))
            }
        }
        val observed=db.rawQuery("SELECT COUNT(*) FROM qai_messages WHERE session_id=? AND recalled=0",arrayOf(id)).use { it.moveToFirst(); it.getInt(0) }
        val confirmed = db.rawQuery("SELECT title,type,summary,updated_at FROM qai_sessions WHERE id=?",arrayOf(id)).use { c ->
            if (!c.moveToFirst()) null else SessionMemory(id,c.getString(0),c.getString(1),c.getString(2),SqliteMemoryRepository.turns(db,id),c.getLong(3))
        }
        if(confirmed != null) return confirmed.copy(observedMessages=observed)
        return db.rawQuery("SELECT title,type,observed_at FROM qai_conversations WHERE id=?",arrayOf(id)).use { c ->
            if(!c.moveToFirst()) null else SessionMemory(id,c.getString(0),c.getString(1),"",emptyList(),c.getLong(2),observed)
        }
    }
    fun deleteSession(context: Context, id: String): Boolean {
        val db=database(context).writableDatabase
        if(id.startsWith("legacy:")) return db.delete("session_memory","session_id=?",arrayOf(id.removePrefix("legacy:")))>0
        db.beginTransaction()
        return try {
            val paths=mediaPaths(db,id)
            val changed=db.delete("qai_sessions","id=?",arrayOf(id)) + db.delete("qai_conversations","id=?",arrayOf(id))
            paths.forEach { java.io.File(it).delete() }
            clearListeners.forEach { it() }
            db.setTransactionSuccessful(); changed>0
        } finally { db.endTransaction() }
    }
    fun clearAllSessions(context: Context): Boolean {
        val db=database(context).writableDatabase
        db.beginTransaction()
        try {
            val paths=mediaPaths(db,null)
            db.delete("qai_sessions",null,null); db.delete("session_memory",null,null); db.delete("qai_conversations",null,null)
            paths.forEach { java.io.File(it).delete() }
            clearListeners.forEach { it() }
            db.setTransactionSuccessful()
        }
        finally { db.endTransaction() }
        return true
    }
    private fun mediaPaths(db: SQLiteDatabase, id: String?): List<String> = db.rawQuery(
        "SELECT path FROM qai_media" + if(id==null) "" else " WHERE session_id=?",id?.let { arrayOf(it) }).use { c ->
        buildList { while(c.moveToNext()) add(c.getString(0)) }
    }
}

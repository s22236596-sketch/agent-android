package com.agent.app

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

enum class Status { QUEUED, STREAMING, DONE, FAILED, CANCELLED, INTERRUPTED }
enum class Kind { IMAGE, VIDEO, AUDIO, PDF, DOC, ZIP, TEXT, OTHER }

data class Chat(val id: String, val title: String, val updated: Long)
data class Att(val path: String, val name: String, val mime: String, val kind: Kind, val size: Long, val durationMs: Long = 0)
data class Msg(
    val id: String, val chatId: String, val role: String, val text: String,
    val status: Status, val generationId: String?, val error: String?,
    val created: Long, val backend: String?, val meta: String?, val attachments: List<Att> = emptyList(),
)

/** All persistence. Every write bumps [version] so the UI re-reads. */
class Db(context: Context) : SQLiteOpenHelper(context, "agent.db", null, 2) {
    val version = MutableStateFlow(0L)
    private fun changed() = version.update { it + 1 }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE chats(id TEXT PRIMARY KEY, title TEXT NOT NULL, updated INTEGER NOT NULL)")
        db.execSQL(
            "CREATE TABLE messages(id TEXT PRIMARY KEY, chat_id TEXT NOT NULL REFERENCES chats(id) ON DELETE CASCADE," +
                "role TEXT NOT NULL, text TEXT NOT NULL, status TEXT NOT NULL, generation_id TEXT UNIQUE, error TEXT," +
                "attach_path TEXT, attach_name TEXT, created INTEGER NOT NULL, backend TEXT, meta TEXT)"
        )
        db.execSQL("CREATE INDEX idx_messages_chat ON messages(chat_id, created)")
        createAttachments(db)
    }

    private fun createAttachments(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE attachments(message_id TEXT NOT NULL REFERENCES messages(id) ON DELETE CASCADE," +
                "path TEXT NOT NULL, name TEXT NOT NULL, mime TEXT NOT NULL, kind TEXT NOT NULL, size INTEGER NOT NULL, duration INTEGER NOT NULL)"
        )
        db.execSQL("CREATE INDEX idx_attachments_message ON attachments(message_id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE messages ADD COLUMN meta TEXT")
            createAttachments(db)
            db.execSQL(
                "INSERT INTO attachments SELECT id, attach_path, attach_name, 'text/plain', 'TEXT', 0, 0 FROM messages WHERE attach_path IS NOT NULL"
            )
        }
    }

    /** A process that died mid-answer must not look like it is still generating. */
    fun recover() {
        writableDatabase.execSQL("UPDATE messages SET status='INTERRUPTED' WHERE status IN ('STREAMING','QUEUED')")
        changed()
    }

    fun createChat(firstText: String): String {
        val id = UUID.randomUUID().toString()
        writableDatabase.insertOrThrow("chats", null, ContentValues().apply {
            put("id", id)
            put("title", firstText.trim().replace('\n', ' ').take(48).ifEmpty { "New chat" })
            put("updated", System.currentTimeMillis())
        })
        changed()
        return id
    }

    fun chats(query: String): List<Chat> {
        val like = "%" + query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        return readableDatabase.rawQuery(
            "SELECT id,title,updated FROM chats c WHERE title LIKE ? ESCAPE '\\' OR EXISTS" +
                "(SELECT 1 FROM messages m WHERE m.chat_id=c.id AND m.text LIKE ? ESCAPE '\\') ORDER BY updated DESC",
            arrayOf(like, like)
        ).use { c -> buildList { while (c.moveToNext()) add(Chat(c.getString(0), c.getString(1), c.getLong(2))) } }
    }

    fun rename(chatId: String, title: String) {
        writableDatabase.update("chats", ContentValues().apply { put("title", title) }, "id=?", arrayOf(chatId))
        changed()
    }

    fun delete(chatId: String) {
        writableDatabase.delete("chats", "id=?", arrayOf(chatId))
        changed()
    }

    private var lastStamp = 0L

    @Synchronized
    private fun stamp(): Long = maxOf(System.currentTimeMillis(), lastStamp + 1).also { lastStamp = it }

    fun add(chatId: String, role: String, text: String, status: Status, generationId: String? = null,
            attachments: List<Att> = emptyList()): String {
        val id = UUID.randomUUID().toString()
        val now = stamp()
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.insertOrThrow("messages", null, ContentValues().apply {
                put("id", id); put("chat_id", chatId); put("role", role); put("text", text)
                put("status", status.name); put("generation_id", generationId); put("created", now)
            })
            attachments.forEach { a ->
                db.insertOrThrow("attachments", null, ContentValues().apply {
                    put("message_id", id); put("path", a.path); put("name", a.name); put("mime", a.mime)
                    put("kind", a.kind.name); put("size", a.size); put("duration", a.durationMs)
                })
            }
            db.update("chats", ContentValues().apply { put("updated", now) }, "id=?", arrayOf(chatId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        changed()
        return id
    }

    fun setAnswer(id: String, text: String, status: Status, error: String? = null, backend: String? = null, meta: String? = null) {
        writableDatabase.update("messages", ContentValues().apply {
            put("text", text); put("status", status.name); put("error", error)
            if (backend != null) put("backend", backend)
            if (meta != null) put("meta", meta)
        }, "id=?", arrayOf(id))
        changed()
    }

    fun messages(chatId: String): List<Msg> {
        val attachments = HashMap<String, MutableList<Att>>()
        readableDatabase.rawQuery(
            "SELECT a.* FROM attachments a JOIN messages m ON m.id=a.message_id WHERE m.chat_id=?", arrayOf(chatId)
        ).use { c ->
            while (c.moveToNext()) attachments.getOrPut(c.getString(0)) { mutableListOf() }.add(
                Att(c.getString(1), c.getString(2), c.getString(3), Kind.valueOf(c.getString(4)), c.getLong(5), c.getLong(6))
            )
        }
        return readableDatabase.rawQuery("SELECT * FROM messages WHERE chat_id=? ORDER BY created", arrayOf(chatId))
            .use { c -> buildList { while (c.moveToNext()) add(c.toMsg().let { it.copy(attachments = attachments[it.id].orEmpty()) }) } }
    }

    fun message(id: String): Msg? =
        readableDatabase.rawQuery("SELECT * FROM messages WHERE id=?", arrayOf(id))
            .use { c -> if (c.moveToFirst()) c.toMsg() else null }

    private fun Cursor.str(n: String): String? = getString(getColumnIndexOrThrow(n))
    private fun Cursor.toMsg() = Msg(
        str("id")!!, str("chat_id")!!, str("role")!!, str("text")!!, Status.valueOf(str("status")!!),
        str("generation_id"), str("error"), getLong(getColumnIndexOrThrow("created")), str("backend"), str("meta"),
    )
}

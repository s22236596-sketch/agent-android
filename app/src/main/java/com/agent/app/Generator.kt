package com.agent.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Runs generations outside the UI. One engine, so requests from different chats queue up. */
class Generator(private val app: AgentApp) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val jobs = ConcurrentHashMap<String, Job>() // messageId -> job
    @Volatile private var running: String? = null

    val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun send(chatId: String, text: String, attachPath: String?, attachName: String?) {
        app.db.add(chatId, "user", text, Status.DONE, attachPath = attachPath, attachName = attachName)
        val answer = app.db.add(chatId, "model", "", Status.QUEUED, UUID.randomUUID().toString())
        start(answer)
    }

    fun retry(messageId: String) {
        if (jobs.containsKey(messageId)) return
        app.db.setAnswer(messageId, "", Status.QUEUED)
        start(messageId)
    }

    fun stop(messageId: String) {
        if (running == messageId) app.llm.cancel()
        jobs[messageId]?.cancel()
    }

    val busy get() = jobs.isNotEmpty()

    fun stopAll() = jobs.keys.toList().forEach(::stop)

    private fun start(messageId: String) {
        ContextCompat.startForegroundService(app, Intent(app, GenService::class.java))
        val job = scope.launch(start = CoroutineStart.LAZY) { run(messageId) }
        if (jobs.putIfAbsent(messageId, job) != null) return
        job.invokeOnCompletion {
            jobs.remove(messageId)
            app.db.message(messageId)?.let { m ->
                if (m.status == Status.QUEUED) app.db.setAnswer(messageId, "", Status.CANCELLED)
            }
            if (jobs.isEmpty()) app.stopService(Intent(app, GenService::class.java))
        }
        job.start()
    }

    private suspend fun run(messageId: String) = lock.withLock {
        val answer = app.db.message(messageId) ?: return@withLock
        val all = app.db.messages(answer.chatId).filter { it.created < answer.created }
        val userIndex = all.indexOfLast { it.role == "user" }
        if (userIndex < 0) return@withLock
        val user = all[userIndex]
        val out = StringBuilder()
        running = messageId
        try {
            app.db.setAnswer(messageId, "", Status.STREAMING)
            val model = app.models.installed().let { list ->
                list.firstOrNull { it.name == prefs.getString("model", null) } ?: list.firstOrNull()
            } ?: error("Koi model nahi hai. Menu → Settings se download ya import karo.")
            app.llm.load(model, prefs.getBoolean("gpu", true))

            // Keep only complete turns, newest first, within a rough context budget.
            var budget = 6000
            val history = all.take(userIndex)
                .filter { it.status == Status.DONE && it.text.isNotBlank() }
                .reversed()
                .takeWhile { budget -= it.text.length; budget >= 0 }
                .reversed()
                .dropWhile { it.role != "user" }

            var prompt = user.text
            user.attachPath?.let { path ->
                val content = java.io.File(path).readText().take(6000)
                prompt = "Attached file \"${user.attachName}\":\n```\n$content\n```\n\n$prompt"
            }

            var saved = 0L
            app.llm.generate(history, prompt, prefs.getBoolean("thinking", false)) { piece ->
                out.append(piece)
                val now = System.currentTimeMillis()
                if (now - saved > 150) {
                    saved = now
                    app.db.setAnswer(messageId, out.toString(), Status.STREAMING)
                }
            }
            app.db.setAnswer(messageId, out.toString(), Status.DONE, backend = app.llm.state.value.backend)
        } catch (e: CancellationException) {
            app.db.setAnswer(messageId, out.toString(), Status.CANCELLED)
            throw e
        } catch (t: Throwable) {
            val message = if (t is OutOfMemoryError) "Memory kam pad gayi. Dusre apps band karke retry karo." else t.message
            app.db.setAnswer(messageId, out.toString(), Status.FAILED, error = message ?: t.javaClass.simpleName)
        } finally {
            running = null
        }
    }
}

class GenService : Service() {
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            (application as AgentApp).generator.stopAll()
            return START_NOT_STICKY
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("gen", "Generation", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, GenService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val note = Notification.Builder(this, "gen")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("AGENT jawab bana raha hai")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, note)
        }
        if (wake == null) {
            wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "agent:gen").apply { acquire(15 * 60_000L) }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wake?.let { if (it.isHeld) it.release() }
        wake = null
    }

    private companion object { const val STOP = "com.agent.app.STOP" }
}

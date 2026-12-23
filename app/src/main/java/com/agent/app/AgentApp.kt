package com.agent.app

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.net.Uri
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import kotlinx.coroutines.flow.MutableStateFlow

enum class NoticeKind { INFO, SUCCESS, WARNING, ERROR }
data class AppNotice(val id: Long, val text: String, val kind: NoticeKind = NoticeKind.INFO)

class AgentApp : Application() {
    lateinit var db: Db
    lateinit var llm: Llm
    lateinit var models: Models
    lateinit var secrets: Secrets
    lateinit var approvals: Approvals
    lateinit var mcp: McpManager
    lateinit var generator: Generator

    /** Unsent composer text and files per chat ("" is the new chat). */
    val drafts = mutableStateMapOf<String, String>()
    private val files = HashMap<String, SnapshotStateList<Att>>()
    fun attachments(chatId: String) = files.getOrPut(chatId) { mutableStateListOf() }

    /** Reactive app-wide preferences so Chat, Settings, and Plugins never show stale values. */
    var webEnabled by mutableStateOf(false)
    var thinkingEnabled by mutableStateOf(false)
    var effortLevel by mutableStateOf(Effort.MEDIUM)
    var contextTokens by mutableIntStateOf(4096)
    var animationsEnabled by mutableStateOf(true)
    var showTokens by mutableStateOf(true)
    var gpuEnabled by mutableStateOf(true)
    var bgNotifications by mutableStateOf(true)
    var githubToolsEnabled by mutableStateOf(true)
    var selectedModel by mutableStateOf<String?>(null)
    var fontScale by mutableFloatStateOf(1f)
    var lineSpacing by mutableFloatStateOf(1.35f)

    /** Global animated toast/banner notices. */
    val notice = MutableStateFlow<AppNotice?>(null)
    /** Deep link URI from browser OAuth callback (agent://oauth/callback). */
    val oauthCallback = MutableStateFlow<Uri?>(null)
    /** Chat ID requested by tapping a background notification. */
    val pendingOpenChat = MutableStateFlow<String?>(null)

    @Volatile private var startedActivities = 0
    val isForeground get() = startedActivities > 0

    fun postNotice(text: String, kind: NoticeKind = NoticeKind.INFO) {
        notice.value = AppNotice(System.nanoTime(), text, kind)
    }

    fun clearNotice() {
        notice.value = null
    }

    fun syncPrefs() {
        val prefs = generator.prefs
        webEnabled = prefs.getBoolean("web", false)
        thinkingEnabled = prefs.getBoolean("thinking", false)
        effortLevel = Effort.entries.firstOrNull { it.name == prefs.getString("effort", null) } ?: Effort.MEDIUM
        contextTokens = prefs.getInt("contextTokens", 4096).coerceIn(4096, 32768)
        animationsEnabled = prefs.getBoolean("animations", true)
        showTokens = prefs.getBoolean("showTokens", true)
        gpuEnabled = prefs.getBoolean("gpu", true)
        bgNotifications = prefs.getBoolean("bgNotifications", true)
        githubToolsEnabled = prefs.getBoolean("githubTools", true)
        selectedModel = prefs.getString("model", null)
        fontScale = prefs.getFloat("fontScale", 1f)
        lineSpacing = prefs.getFloat("lineSpacing", 1.35f)
        Appearance.scale = fontScale
        Appearance.spacing = lineSpacing
    }

    fun setBoolPref(key: String, value: Boolean) {
        generator.prefs.edit().putBoolean(key, value).apply()
        syncPrefs()
    }

    fun setIntPref(key: String, value: Int) {
        generator.prefs.edit().putInt(key, value).apply()
        syncPrefs()
    }

    fun setEffortPref(effort: Effort) {
        generator.prefs.edit().putString("effort", effort.name).apply()
        syncPrefs()
    }

    fun setModelPref(name: String?) {
        generator.prefs.edit().apply {
            if (name == null) remove("model") else putString("model", name)
        }.apply()
        syncPrefs()
    }

    override fun onCreate() {
        super.onCreate()
        Diag.init(this)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            Diag.log("crash", error)
            previous?.uncaughtException(thread, error)
        }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) { startedActivities++ }
            override fun onActivityStopped(activity: Activity) { startedActivities = (startedActivities - 1).coerceAtLeast(0) }
            override fun onActivityCreated(a: Activity, s: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        db = Db(this).also { it.recover() }
        llm = Llm(this)
        models = Models(this)
        secrets = Secrets(this)
        approvals = Approvals()
        mcp = McpManager(this, secrets, approvals)
        generator = Generator(this)
        approvals.onRequest = { req ->
            if (!isForeground && bgNotifications) generator.notifyApproval(req)
        }
        approvals.onCleared = { generator.clearApprovalNotification() }
        syncPrefs()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Free the model only when the app is far in the background; active generation holds a foreground service.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND && !generator.busy) llm.unload()
    }
}

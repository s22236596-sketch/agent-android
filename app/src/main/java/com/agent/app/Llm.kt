@file:OptIn(com.google.ai.edge.litertlm.ExperimentalApi::class)

package com.agent.app

import android.app.ActivityManager
import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.tool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.io.File

data class LlmState(
    val loading: Boolean = false,
    val model: String? = null,
    val backend: String? = null,
    val vision: Boolean = false,
    val audio: Boolean = false,
    val maxTokens: Int = 4096,
    val note: String? = null,
    val usedMb: Long = 0,
)

enum class Effort(val label: String, val thinkingBudget: Int, val maxOutput: Int, val results: Int, val history: Int) {
    LOW("Low", 256, 768, 3, 4000),
    MEDIUM("Medium", 1024, 1536, 5, 6000),
    MAX("Max", 2048, 3072, 8, 8000),
}

val CONTEXT_OPTIONS = listOf(4096, 8192, 16384, 32768)

/** Owns the single LiteRT-LM engine. Callers must serialize access (see Generator). */
class Llm(private val context: Context) {
    val state = MutableStateFlow(LlmState())
    private var engine: Engine? = null
    @Volatile private var active: Conversation? = null

    fun availableMb(): Long {
        val info = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        return info.availMem / 1_000_000
    }

    fun totalMb(): Long {
        val info = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        return info.totalMem / 1_000_000
    }

    private class Plan(val gpu: Boolean, val vision: Boolean, val audio: Boolean, val maxTokens: Int)

    suspend fun load(model: File, preferGpu: Boolean, requestedTokens: Int = 4096) = withContext(Dispatchers.IO) {
        val targetTokens = requestedTokens.coerceIn(4096, 32768)
        if (engine != null && state.value.model == model.name && state.value.maxTokens == targetTokens) return@withContext
        unload()
        val free = availableMb()
        check(free > 700) { "RAM bahut kam hai ($free MB free). Dusre apps band karo." }
        state.value = LlmState(loading = true, model = model.name, maxTokens = targetTokens)
        val multimodal = model.name.startsWith("gemma-4", ignoreCase = true) || model.name.startsWith("gemma-3n", ignoreCase = true)
        val tokenPlans = if (targetTokens > 4096) listOf(targetTokens, 4096) else listOf(4096)
        val plans = buildList {
            for (tokens in tokenPlans) {
                for (gpu in if (preferGpu) listOf(true, false) else listOf(false)) {
                    if (multimodal) add(Plan(gpu, vision = true, audio = true, maxTokens = tokens))
                    add(Plan(gpu, vision = false, audio = false, maxTokens = tokens))
                }
            }
        }
        val failures = mutableListOf<String>()
        val coroutineContext = currentCoroutineContext()
        for (plan in plans) {
            try {
                coroutineContext.ensureActive()
                val e = Engine(
                    EngineConfig(
                        modelPath = model.absolutePath,
                        backend = if (plan.gpu) Backend.GPU() else Backend.CPU(),
                        visionBackend = if (plan.vision) (if (plan.gpu) Backend.GPU() else Backend.CPU()) else null,
                        audioBackend = if (plan.audio) Backend.CPU() else null,
                        maxNumTokens = plan.maxTokens,
                        cacheDir = context.cacheDir.absolutePath,
                    )
                )
                try {
                    e.initialize()
                    coroutineContext.ensureActive()
                } catch (t: Throwable) {
                    runCatching { e.close() }
                    throw t
                }
                engine = e
                val fallbackNotes = buildList {
                    if (failures.isNotEmpty()) add("Fallback hua: ${failures.last()}")
                    if (plan.maxTokens < targetTokens) add("Context ${targetTokens / 1024}K ki jagah ${plan.maxTokens / 1024}K pe load hua")
                }
                state.value = LlmState(
                    model = model.name,
                    backend = if (plan.gpu) "GPU" else "CPU",
                    vision = plan.vision,
                    audio = plan.audio,
                    maxTokens = plan.maxTokens,
                    note = fallbackNotes.joinToString(" • ").ifEmpty { null },
                    usedMb = maxOf(0, free - availableMb()),
                )
                return@withContext
            } catch (t: Throwable) {
                if (t is CancellationException) {
                    state.value = LlmState()
                    throw t
                }
                Diag.log("load ${if (plan.gpu) "GPU" else "CPU"} vision=${plan.vision} ctx=${plan.maxTokens}", t)
                failures += "${if (plan.gpu) "GPU" else "CPU"} ${plan.maxTokens / 1024}K: ${t.message?.take(160)}"
            }
        }
        state.value = LlmState(note = "Load failed: ${failures.lastOrNull()}")
        error("Model load nahi hua. ${failures.lastOrNull()}")
    }

    fun unload() {
        runCatching { active?.cancelProcess() }
        runCatching { engine?.close() }
        active = null
        engine = null
        state.value = LlmState()
    }

    class Request(
        val history: List<Msg>, val text: String, val images: List<String>, val audio: List<String>,
        val system: String, val tools: List<AgentTool>, val thinking: Boolean, val effort: Effort,
    )

    /** History is rebuilt from the database each turn, so chats can never leak into each other. */
    suspend fun generate(request: Request, run: ToolRun, onThought: () -> Unit, onText: (String) -> Unit) = withContext(Dispatchers.IO) {
        val e = checkNotNull(engine) { "Model loaded nahi hai" }
        val providers = request.tools.map { t ->
            tool(object : OpenApiTool {
                override fun getToolDescriptionJsonString() = t.description()
                override fun execute(paramsJsonString: String) = t.execute(paramsJsonString, run)
            })
        }
        ExperimentalFlags.enableBenchmark = true
        val conversation = e.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(request.system),
                initialMessages = request.history.map { if (it.role == "user") Message.user(it.text) else Message.model(it.text) },
                tools = providers,
                automaticToolCalling = true,
                thinkingConfig = ThinkingConfig(request.thinking, request.effort.thinkingBudget),
                maxOutputToken = request.effort.maxOutput,
            )
        )
        active = conversation
        try {
            val parts = buildList<Content> {
                if (state.value.vision) request.images.forEach { add(Content.ImageFile(it)) }
                if (state.value.audio) request.audio.forEach { add(Content.AudioFile(it)) }
                add(Content.Text(request.text))
            }
            val extra: Map<String, Any> = mapOf("enable_thinking" to request.thinking)
            conversation.sendMessageAsync(Contents.of(*parts.toTypedArray()), extraContext = extra).collect { chunk ->
                if (chunk.channels.isNotEmpty()) onThought()
                onText(chunk.toString())
            }
            runCatching {
                val info = conversation.getBenchmarkInfo()
                run.tokens = org.json.JSONObject()
                    .put("input", info.lastPrefillTokenCount)
                    .put("output", info.lastDecodeTokenCount)
                    .put("tps", info.lastDecodeTokensPerSecond)
            }
        } finally {
            active = null
            runCatching { conversation.close() }
        }
    }

    fun cancel() {
        runCatching { active?.cancelProcess() }
    }
}

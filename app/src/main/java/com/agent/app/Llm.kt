package com.agent.app

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.io.File

data class LlmState(val loading: Boolean = false, val model: String? = null, val backend: String? = null, val note: String? = null)

/** Owns the single LiteRT-LM engine. Callers must serialize access (see Generator). */
class Llm(private val context: Context) {
    val state = MutableStateFlow(LlmState())
    private var engine: Engine? = null
    @Volatile private var active: Conversation? = null

    suspend fun load(model: File, preferGpu: Boolean) = withContext(Dispatchers.IO) {
        if (engine != null && state.value.model == model.name) return@withContext
        unload()
        state.value = LlmState(loading = true, model = model.name)
        var gpuError: String? = null
        val attempts = if (preferGpu) listOf("GPU", "CPU") else listOf("CPU")
        for (name in attempts) {
            try {
                val backend = if (name == "GPU") Backend.GPU() else Backend.CPU()
                val e = Engine(
                    EngineConfig(
                        modelPath = model.absolutePath,
                        backend = backend,
                        maxNumTokens = 4096,
                        cacheDir = context.cacheDir.absolutePath,
                    )
                )
                try {
                    e.initialize()
                } catch (t: Throwable) {
                    runCatching { e.close() }
                    throw t
                }
                engine = e
                state.value = LlmState(model = model.name, backend = name, note = gpuError?.let { "GPU failed: $it" })
                return@withContext
            } catch (t: Throwable) {
                if (name == "GPU") gpuError = t.message else {
                    state.value = LlmState(note = "Load failed: ${t.message}")
                    throw t
                }
            }
        }
    }

    fun unload() {
        runCatching { engine?.close() }
        engine = null
        state.value = LlmState()
    }

    /** [history] is rebuilt from the database each turn, so chats can never leak into each other. */
    suspend fun generate(history: List<Msg>, prompt: String, thinking: Boolean, onText: (String) -> Unit) =
        withContext(Dispatchers.IO) {
            val e = checkNotNull(engine) { "Model loaded nahi hai" }
            val initial = history.map { if (it.role == "user") Message.user(it.text) else Message.model(it.text) }
            val conversation = e.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(
                        "You are AGENT, a helpful personal assistant running offline on the user's phone. " +
                            "Reply in the user's language. You have no internet access. Use Markdown, and fenced blocks for code."
                    ),
                    initialMessages = initial,
                )
            )
            active = conversation
            try {
                val extra: Map<String, Any> = mapOf("enable_thinking" to thinking)
                conversation.sendMessageAsync(Contents.of(Content.Text(prompt)), extraContext = extra)
                    .collect { chunk -> onText(chunk.toString()) }
            } finally {
                active = null
                runCatching { conversation.close() }
            }
        }

    fun cancel() {
        runCatching { active?.cancelProcess() }
    }
}

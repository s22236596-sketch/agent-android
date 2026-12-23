package com.agent.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings as SystemSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

private fun granted(context: Context, permission: String) =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

fun openAppSettings(context: Context) {
    context.startActivity(Intent(SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
}

@Composable
fun ChatScreen(app: AgentApp, chatId: String, open: (String) -> Unit, go: (Screen) -> Unit) {
    val version by app.db.version.collectAsState()
    val llm by app.llm.state.collectAsState()
    val messages = remember(version, chatId) { if (chatId.isEmpty()) emptyList() else app.db.messages(chatId) }
    val list = rememberLazyListState()
    var menu by remember { mutableStateOf(false) }
    var viewing by remember { mutableStateOf<Att?>(null) }
    val animate = app.generator.prefs.getBoolean("animations", true)

    // Follow the answer only while the user is already at the bottom.
    LaunchedEffect(chatId, messages.size) { if (messages.isNotEmpty()) list.scrollToItem(messages.lastIndex, Int.MAX_VALUE / 2) }
    LaunchedEffect(messages.lastOrNull()?.text, messages.lastOrNull()?.meta) {
        val last = list.layoutInfo.visibleItemsInfo.lastOrNull() ?: return@LaunchedEffect
        if (last.index == messages.lastIndex && last.offset + last.size - list.layoutInfo.viewportEndOffset < 160) {
            list.scrollToItem(messages.lastIndex, Int.MAX_VALUE / 2)
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopBar("AGENT") {
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.Menu, "Menu") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("New Chat") }, { menu = false; open("") })
                    DropdownMenuItem({ Text("Settings") }, { menu = false; go(Screen.SETTINGS) })
                    DropdownMenuItem({ Text("Chat History") }, { menu = false; go(Screen.HISTORY) })
                    DropdownMenuItem({ Text("Plugins") }, { menu = false; go(Screen.PLUGINS) })
                }
            }
        }
        if (messages.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(if (app.models.installed().isEmpty()) "Pehle Settings se model download karo" else "Kya poochna hai?", color = Dim)
            }
        } else LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            items(messages, key = { it.id }) { m ->
                Box(if (animate) Modifier.animateContentSize() else Modifier) { MessageItem(app, m, llm) { viewing = it } }
            }
        }
        Composer(app, chatId, messages, open, go) { viewing = it }
    }
    viewing?.let { Viewer(it) { viewing = null } }
}

@Composable
private fun Composer(app: AgentApp, chatId: String, messages: List<Msg>, open: (String) -> Unit, go: (Screen) -> Unit, view: (Att) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = app.generator.prefs
    val files = app.attachments(chatId)
    val draft = app.drafts[chatId].orEmpty()
    var plus by remember { mutableStateOf(false) }
    var web by remember { mutableStateOf(app.generator.web) }
    var thinking by remember { mutableStateOf(app.generator.thinking) }
    var effort by remember { mutableStateOf(app.generator.effort) }
    var error by remember(chatId) { mutableStateOf<String?>(null) }
    var denied by remember { mutableStateOf<String?>(null) }
    var toolList by remember { mutableStateOf(false) }
    var copying by remember { mutableIntStateOf(0) }
    var recording by remember { mutableStateOf(false) }
    var camera by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val recorder = remember { Recorder() }
    DisposableEffect(Unit) { onDispose { recorder.cancel() } }
    val running = messages.lastOrNull { it.status == Status.STREAMING || it.status == Status.QUEUED }

    fun add(uris: List<Uri>) {
        scope.launch {
            copying++
            error = null
            val room = (10 - files.size).coerceAtLeast(0)
            uris.take(room).forEach { uri ->
                runCatching { withContext(Dispatchers.IO) { Files.import(context, uri) } }
                    .onSuccess { files.add(it) }
                    .onFailure { Diag.log("attach", it); error = it.message }
            }
            if (uris.size > room) error = "Ek message mein 10 files tak"
            copying--
        }
    }

    val pickMedia = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { add(it) }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { add(it) }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val path = camera
        if (ok && path != null) File(path).let { f -> files.add(Att(f.absolutePath, "Photo.jpg", "image/jpeg", Kind.IMAGE, f.length())) }
        else path?.let { File(it).delete() }
        camera = null
    }
    fun openCamera() {
        val file = File(Files.dir(context), "${UUID.randomUUID()}.jpg")
        camera = file.absolutePath
        runCatching { takePhoto.launch(FileProvider.getUriForFile(context, "com.agent.app.files", file)) }
            .onFailure { error = "Camera app nahi mili" }
    }
    fun record() {
        runCatching { recorder.start() }.onSuccess { recording = true }.onFailure { error = it.message }
    }
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) openCamera() else denied = "Photo lene ke liye Camera permission chahiye."
    }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) record() else denied = "Voice record karne ke liye Microphone permission chahiye."
    }
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    fun send() {
        if (Build.VERSION.SDK_INT >= 33 && !granted(context, Manifest.permission.POST_NOTIFICATIONS)) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        val text = draft.trim()
        val sending = files.toList()
        val id = chatId.ifEmpty { app.db.createChat(text.ifEmpty { sending.first().name }) }
        app.generator.send(id, text, sending)
        app.drafts.remove(chatId)
        files.clear()
        open(id)
    }

    error?.let { Text(it, color = Color(0xFFE5877A), fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp)) }
    Surface(color = CardColor, shape = RoundedCornerShape(22.dp), border = BorderStroke(1.dp, Line),
        modifier = Modifier.fillMaxWidth().padding(8.dp)) {
        Column {
            if (files.isNotEmpty() || copying > 0) LazyRow(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                items(files) { a -> AttachmentCard(a, { view(a) }) { files.remove(a); File(a.path).delete() } }
                if (copying > 0) item { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) }
            }
            if (web || thinking) Text(
                listOfNotNull("Web search".takeIf { web }, "Thinking • ${effort.label}".takeIf { thinking }).joinToString("  •  "),
                fontSize = 11.sp, color = Dim, modifier = Modifier.padding(start = 18.dp, top = 6.dp),
            )
            if (recording) RecordingBar(recorder,
                cancel = { recorder.cancel(); recording = false },
                stop = {
                    runCatching { recorder.stop(context) }.onSuccess { files.add(it) }.onFailure { error = it.message }
                    recording = false
                })
            else Row(Modifier.padding(4.dp), verticalAlignment = Alignment.Bottom) {
                Box {
                    IconButton(onClick = { plus = true }) { Icon(Icons.Default.Add, "Add") }
                    DropdownMenu(plus, { plus = false }) {
                        @Composable
                        fun item(label: String, action: () -> Unit) = DropdownMenuItem({ Text(label, fontSize = 14.sp) }, action, Modifier.height(40.dp))
                        Text("Attachments", fontSize = 11.sp, color = Dim, modifier = Modifier.padding(horizontal = 12.dp))
                        item("Camera") { plus = false; if (granted(context, Manifest.permission.CAMERA)) openCamera() else askCamera.launch(Manifest.permission.CAMERA) }
                        item("Photos") { plus = false; pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                        item("Videos") { plus = false; pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) }
                        item("Files & documents") { plus = false; pickFiles.launch(arrayOf("*/*")) }
                        item("ZIP") { plus = false; pickFiles.launch(arrayOf("application/zip", "application/x-zip-compressed")) }
                        item("Audio") { plus = false; pickFiles.launch(arrayOf("audio/*")) }
                        HorizontalDivider()
                        Text("Agent tools", fontSize = 11.sp, color = Dim, modifier = Modifier.padding(horizontal = 12.dp))
                        item("Web search: " + if (web) "ON" else "OFF") { web = !web; prefs.edit().putBoolean("web", web).apply() }
                        item("Thinking: " + if (thinking) "ON" else "OFF") { thinking = !thinking; prefs.edit().putBoolean("thinking", thinking).apply() }
                        item("Effort: ${effort.label}") {
                            effort = Effort.entries[(effort.ordinal + 1) % Effort.entries.size]
                            prefs.edit().putString("effort", effort.name).apply()
                        }
                        item("Provider & model") { plus = false; go(Screen.SETTINGS) }
                        item("Available tools") { plus = false; toolList = true }
                    }
                }
                BasicTextField(
                    value = draft, onValueChange = { app.drafts[chatId] = it }, maxLines = 6,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
                    modifier = Modifier.weight(1f).padding(vertical = 12.dp, horizontal = 4.dp),
                    decorationBox = { field -> Box { if (draft.isEmpty()) Text("Message Agent...", color = Dim); field() } },
                )
                IconButton(onClick = {
                    if (granted(context, Manifest.permission.RECORD_AUDIO)) record() else askMic.launch(Manifest.permission.RECORD_AUDIO)
                }) { Icon(Icons.Default.Mic, "Voice", tint = Dim) }
                val ready = (draft.isNotBlank() || files.isNotEmpty()) && running == null && copying == 0
                if (running != null) {
                    FilledIconButton(onClick = { app.generator.stop(running.id) }) { Icon(Icons.Default.Stop, "Stop") }
                } else {
                    FilledIconButton(enabled = ready, onClick = ::send) { Icon(Icons.Default.ArrowUpward, "Send") }
                }
            }
        }
    }
    denied?.let { why ->
        AlertDialog({ denied = null },
            confirmButton = { TextButton({ denied = null; openAppSettings(context) }) { Text("Settings kholo") } },
            dismissButton = { TextButton({ denied = null }) { Text("Band karo") } },
            text = { Text(why) })
    }
    if (toolList) {
        val states by app.mcp.states.collectAsState()
        val names = buildList {
            add("Read attached files (hamesha)")
            if (web) addAll(listOf("web_search", "fetch_page", "check_download", "image_search")) else add("Web tools OFF")
            if (app.secrets.get("github") != null && prefs.getBoolean("githubTools", true)) add("GitHub tools")
            app.mcp.servers.value.filter { it.enabled }.forEach { s -> add("MCP ${s.name}: ${states[s.id]?.tools?.size ?: 0} tools") }
        }
        AlertDialog({ toolList = false }, confirmButton = { TextButton({ toolList = false }) { Text("OK") } },
            title = { Text("Available tools") }, text = { Text(names.joinToString("\n")) })
    }
}

@Composable
private fun RecordingBar(recorder: Recorder, cancel: () -> Unit, stop: () -> Unit) {
    val level by recorder.level.collectAsState()
    val elapsed by recorder.elapsed.collectAsState()
    val levels = remember { mutableStateListOf<Float>() }
    LaunchedEffect(elapsed) {
        levels.add(level)
        if (levels.size > 30) levels.removeAt(0)
        if (elapsed >= 30_000) stop()
    }
    Row(Modifier.padding(4.dp).height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(cancel) { Icon(Icons.Default.Close, "Cancel recording") }
        Text("● ${timeText(elapsed)}", color = Color(0xFFE5877A), fontSize = 13.sp)
        Row(Modifier.weight(1f).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
            levels.forEach { Box(Modifier.width(3.dp).height((3 + it * 34).dp).background(Color(0xFFD9D9DE), RoundedCornerShape(2.dp))) }
        }
        FilledIconButton(stop) { Icon(Icons.Default.Stop, "Stop recording") }
    }
}

private fun objects(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { a.getJSONObject(it) }

@Composable
private fun MessageItem(app: AgentApp, m: Msg, llm: LlmState, view: (Att) -> Unit) {
    if (m.role == "user") {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (m.attachments.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(m.attachments) { a -> AttachmentCard(a, { view(a) }) }
            }
            if (m.text.isNotEmpty()) Surface(color = CardColor, shape = RoundedCornerShape(16.dp), modifier = Modifier.widthIn(max = 320.dp)) {
                Box(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) { Markdown(m.text) }
            }
        }
        return
    }
    val meta = remember(m.meta) { runCatching { JSONObject(m.meta ?: "{}") }.getOrDefault(JSONObject()) }
    val tools = objects(meta.optJSONArray("tools"))
    val sources = objects(meta.optJSONArray("sources"))
    val groups = objects(meta.optJSONArray("images"))
    val blocks = remember(m.text) { Md.parse(m.text) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (tools.isNotEmpty()) ToolCard(tools, m.status == Status.STREAMING)
        // Each image group sits after the first block that talks about its subject.
        val placed = groups.map { g ->
            val words = g.optString("query").lowercase().split(' ').filter { it.length > 2 }
            blocks.indexOfFirst { b -> b is Block.Prose && words.any { it in b.text.lowercase() } }.coerceAtLeast(0)
        }
        blocks.forEachIndexed { i, block ->
            BlockView(block)
            groups.forEachIndexed { g, group -> if (placed[g] == i) Carousel(group) }
        }
        if (blocks.isEmpty()) groups.forEach { Carousel(it) }
        if (sources.isNotEmpty()) Sources(sources)
        val note = when (m.status) {
            Status.QUEUED -> "Queue mein hai…"
            Status.STREAMING -> when {
                llm.loading -> "Model load ho raha hai…"
                meta.optBoolean("thinking") -> "Soch raha hai…"
                tools.any { it.optString("state") == "running" } -> null
                m.text.isEmpty() -> "Soch raha hai…"
                else -> null
            }
            Status.FAILED -> "Fail: ${m.error}"
            Status.CANCELLED -> "Roka gaya"
            Status.INTERRUPTED -> "Adhoora reh gaya (app band ho gayi thi)"
            Status.DONE -> {
                val t = meta.optJSONObject("tokens")
                listOfNotNull(
                    m.backend,
                    t?.takeIf { app.generator.prefs.getBoolean("showTokens", true) }
                        ?.let { "in ${it.optInt("input")} • out ${it.optInt("output")} tokens • %.1f tok/s".format(it.optDouble("tps")) },
                ).joinToString("  •  ")
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (m.status == Status.STREAMING && m.text.isEmpty()) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
            note?.takeIf { it.isNotEmpty() }?.let { Text(it, fontSize = 12.sp, color = Dim) }
        }
        if (m.status == Status.FAILED || m.status == Status.CANCELLED || m.status == Status.INTERRUPTED) {
            TextButton(onClick = { app.generator.retry(m.id) }) { Text("Retry") }
        }
    }
}

@Composable
private fun ToolCard(tools: List<JSONObject>, streaming: Boolean) {
    var expanded by remember { mutableStateOf(false) }
    Surface(color = CardColor, shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, Line), modifier = Modifier.clickable { expanded = !expanded }) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            val shown = if (expanded || streaming) tools else tools.takeLast(1)
            shown.forEach { t ->
                val mark = when (t.optString("state")) { "running" -> "…"; "done" -> "✓"; else -> "✗" }
                Text("$mark ${t.optString("name")}  ${t.optString("args")}", fontSize = 12.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (expanded) Text(t.optString("detail"), fontSize = 11.sp, color = Dim)
            }
            if (!expanded && !streaming && tools.size > 1) Text("+${tools.size - 1} aur", fontSize = 11.sp, color = Dim)
        }
    }
}

@Composable
private fun Carousel(group: JSONObject) {
    val items = objects(group.optJSONArray("items"))
    var viewing by remember { mutableStateOf<JSONObject?>(null) }
    Column {
        Text(group.optString("query"), fontSize = 13.sp, color = Dim)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(items) { _, item ->
                Column(Modifier.width(if (items.size == 1) 280.dp else 170.dp).clickable { viewing = item }) {
                    Picture(item.optString("url"), Modifier.fillMaxWidth().height(if (items.size == 1) 180.dp else 115.dp))
                    Text(item.optString("title"), fontSize = 11.sp, color = Dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    viewing?.let { WebImageViewer(it.optString("url"), it.optString("title"), it.optString("page")) { viewing = null } }
}

@Composable
private fun Sources(sources: List<JSONObject>) {
    val links = LocalUriHandler.current
    Column {
        Text("Sources", fontSize = 12.sp, color = Dim)
        sources.forEachIndexed { i, s ->
            Text(
                "[${i + 1}] ${s.optString("title")}", fontSize = 13.sp, color = Color(0xFF8AB4F8), maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().clickable { runCatching { links.openUri(s.optString("url")) } }.padding(vertical = 3.dp),
            )
        }
    }
}

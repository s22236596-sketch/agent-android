package com.agent.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private fun deleteChat(app: AgentApp, chatId: String) {
    val messages = app.db.messages(chatId)
    messages.forEach { app.generator.stop(it.id) }
    messages.flatMap { it.attachments }.forEach { File(it.path).delete() }
    app.db.delete(chatId)
}

@Composable
fun History(app: AgentApp, currentId: String, open: (String) -> Unit, back: () -> Unit) {
    val version by app.db.version.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var renaming by remember { mutableStateOf<Chat?>(null) }
    var deleting by remember { mutableStateOf<Chat?>(null) }
    val chats = remember(version, query) { app.db.chats(query) }
    Column(Modifier.fillMaxSize()) {
        TopBar("Chat History", back)
        OutlinedTextField(query, { query = it }, placeholder = { Text("Search") }, singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp))
        LazyColumn(Modifier.weight(1f)) {
            items(chats, key = { it.id }) { chat ->
                Row(Modifier.fillMaxWidth().clickable { open(chat.id) }.padding(start = 16.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(chat.title, maxLines = 1, modifier = Modifier.weight(1f))
                    IconButton(onClick = { renaming = chat }) { Icon(Icons.Default.Edit, "Rename", tint = Dim) }
                    IconButton(onClick = { deleting = chat }) { Icon(Icons.Default.Delete, "Delete", tint = Dim) }
                }
            }
        }
    }
    renaming?.let { chat ->
        var title by remember(chat.id) { mutableStateOf(chat.title) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename") },
            text = { OutlinedTextField(title, { title = it }, singleLine = true) },
            confirmButton = { TextButton(enabled = title.isNotBlank(), onClick = { app.db.rename(chat.id, title.trim()); renaming = null }) { Text("Save") } },
            dismissButton = { TextButton({ renaming = null }) { Text("Cancel") } },
        )
    }
    deleting?.let { chat ->
        Confirm("Delete chat?", chat.title, { deleting = null }) {
            deleteChat(app, chat.id)
            if (chat.id == currentId) open("")
        }
    }
}

@Composable
private fun Confirm(title: String, text: String, close: () -> Unit, yes: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = { close(); yes() }) { Text("Haan") } },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(color = CardColor, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, Line),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, fontSize = 16.sp)
            content()
        }
    }
}

@Composable
private fun Toggle(label: String, value: Boolean, change: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Switch(value, change)
    }
}

@Composable
private fun Small(text: String) = Text(text, color = Dim, fontSize = 13.sp)

private fun folderSize(f: File?): Long = f?.walkTopDown()?.filter { it.isFile }?.sumOf { it.length() } ?: 0

@Composable
fun SettingsScreen(app: AgentApp, chatId: String, open: (String) -> Unit, back: () -> Unit) {
    val context = LocalContext.current
    val prefs = app.generator.prefs
    val llm by app.llm.state.collectAsState()
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("") }
    var verifying by remember { mutableStateOf(false) }
    var diagnostics by remember { mutableStateOf(false) }
    var wipe by remember { mutableStateOf(false) }
    val installed = remember(tick) { app.models.installed() }
    val selected = prefs.getString("model", null) ?: installed.firstOrNull()?.name

    fun bool(key: String, default: Boolean) = run { tick; prefs.getBoolean(key, default) }
    fun set(key: String, value: Boolean) { prefs.edit().putBoolean(key, value).apply(); tick++ }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            status = "Import ho raha hai…"
            status = runCatching { app.models.import(uri) }.getOrElse { it.message ?: "Import failed" }
            tick++
        }
    }
    LaunchedEffect(Unit) { while (true) { delay(1500); tick++ } }

    LazyColumn(Modifier.fillMaxSize()) {
        item { TopBar("Settings", back) }
        item {
            Section("AI & Models") {
                Small("Provider: Local LiteRT-LM (active). Online providers abhi nahi jode gaye.")
                Small(
                    "Status: " + when {
                        llm.loading -> "loading ${llm.model}"
                        llm.model != null -> "${llm.model}\nBackend: ${llm.backend} • Photo: ${if (llm.vision) "haan" else "nahi"} • Audio: ${if (llm.audio) "haan" else "nahi"} • RAM ~${llm.usedMb} MB"
                        else -> "not loaded"
                    } + (llm.note?.let { "\n$it" } ?: "") + "\nFree RAM: ${remember(tick) { app.llm.availableMb() }} MB",
                )
                installed.forEach { file ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(file.name == selected, {
                            prefs.edit().putString("model", file.name).apply()
                            if (!app.generator.busy) app.llm.unload()
                            tick++
                        })
                        Text("${file.name}\n${sizeText(file.length())} • LiteRT-LM", fontSize = 12.sp, modifier = Modifier.weight(1f))
                        IconButton({ if (!app.generator.busy) { app.llm.unload(); file.delete(); tick++ } }) { Icon(Icons.Default.Delete, "Delete model", tint = Dim) }
                    }
                }
                CATALOG.filter { spec -> installed.none { it.name == spec.file } }.forEach { spec ->
                    val progress = remember(tick) { app.models.progress(spec) }
                    Small(spec.label + (progress?.let { " — $it" } ?: ""))
                    when (progress) {
                        null -> Button(onClick = { app.models.download(spec); tick++ }) { Text("Download") }
                        "ready-to-verify" -> Button(enabled = !verifying, onClick = {
                            verifying = true
                            scope.launch {
                                status = "Checksum check ho raha hai…"
                                status = runCatching { app.models.verify(spec) }.getOrElse { "Verify failed: ${it.message}" }
                                verifying = false
                                tick++
                            }
                        }) { Text("Verify & install") }
                        else -> OutlinedButton(onClick = { app.models.cancel(spec); tick++ }) { Text("Cancel") }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { importer.launch(arrayOf("*/*")) }) { Text("Import") }
                    OutlinedButton(onClick = {
                        scope.launch {
                            val model = installed.firstOrNull { it.name == selected }
                            status = if (model == null) "Pehle model lagao" else if (app.generator.busy) "Jawab chal raha hai, baad mein test karo" else {
                                status = "Model load ho raha hai…"
                                runCatching { app.llm.load(model, bool("gpu", true)); "Provider OK: ${app.llm.state.value.backend}" }.getOrElse { it.message ?: "Fail" }
                            }
                        }
                    }) { Text("Test") }
                    OutlinedButton(onClick = { if (!app.generator.busy) app.llm.unload() }) { Text("Unload") }
                }
                if (status.isNotEmpty()) Small(status)
                Toggle("GPU try karo (fail ho to CPU)", bool("gpu", true)) { set("gpu", it); if (!app.generator.busy) app.llm.unload() }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Effort default", fontSize = 14.sp, modifier = Modifier.weight(1f))
                    val current = run { tick; app.generator.effort }
                    Effort.entries.forEach { e ->
                        FilterChip(current == e, { prefs.edit().putString("effort", e.name).apply(); tick++ }, { Text(e.label) }, Modifier.padding(start = 4.dp))
                    }
                }
            }
        }
        item {
            Section("Web Search") {
                Toggle("Web search ON", bool("web", false)) { set("web", it) }
                var searx by remember { mutableStateOf(prefs.getString("searx", "").orEmpty()) }
                OutlinedTextField(searx, { searx = it; prefs.edit().putString("searx", it.trim()).apply() },
                    label = { Text("SearXNG URL (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Small("Providers: SearXNG (agar diya), DuckDuckGo, Wikipedia. Images: Wikimedia Commons.")
                var timeout by remember { mutableFloatStateOf(prefs.getInt("timeout", 15).toFloat()) }
                Small("Timeout: ${timeout.toInt()} s")
                Slider(timeout, { timeout = it }, valueRange = 5f..60f, onValueChangeFinished = { prefs.edit().putInt("timeout", timeout.toInt()).apply() })
                Toggle("Fail hone par ek baar retry", run { tick; prefs.getInt("retries", 1) > 0 }) { prefs.edit().putInt("retries", if (it) 1 else 0).apply(); tick++ }
            }
        }
        item {
            Section("Chat") {
                Toggle("Thinking mode", bool("thinking", false)) { set("thinking", it) }
                Toggle("Token count dikhao", bool("showTokens", true)) { set("showTokens", it) }
                OutlinedButton({ wipe = true }) { Text("Saari chat history delete karo") }
            }
        }
        item {
            Section("Appearance") {
                Small("Dark grey theme")
                Small("Font size")
                Slider(Appearance.scale, { Appearance.scale = it }, valueRange = 0.85f..1.4f,
                    onValueChangeFinished = { prefs.edit().putFloat("fontScale", Appearance.scale).apply() })
                Small("Text spacing")
                Slider(Appearance.spacing, { Appearance.spacing = it }, valueRange = 1.2f..1.8f,
                    onValueChangeFinished = { prefs.edit().putFloat("lineSpacing", Appearance.spacing).apply() })
                Toggle("Animations", bool("animations", true)) { set("animations", it) }
            }
        }
        item {
            Section("Storage") {
                val info = remember(tick / 4) {
                    "Models: ${sizeText(folderSize(app.models.dir))}\nAttachments: ${sizeText(folderSize(Files.dir(context)))}\n" +
                        "Cache: ${sizeText(folderSize(context.cacheDir))}\nFree: ${sizeText(context.filesDir.usableSpace)}"
                }
                Small(info)
                OutlinedButton({ if (!app.generator.busy) { app.llm.unload(); context.cacheDir.listFiles()?.forEach { it.deleteRecursively() }; tick++ } }) { Text("Clear cache") }
            }
        }
        item {
            Section("Permissions") {
                val list = buildList {
                    add("Camera" to Manifest.permission.CAMERA)
                    add("Microphone" to Manifest.permission.RECORD_AUDIO)
                    if (Build.VERSION.SDK_INT >= 33) add("Notifications" to Manifest.permission.POST_NOTIFICATIONS)
                }
                tick
                list.forEach { (name, permission) ->
                    Small("$name: " + if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) "Allowed" else "Use karne par poocha jayega")
                }
                Small("Photos aur files: system picker se, permission ki zaroorat nahi")
                OutlinedButton({ openAppSettings(context) }) { Text("Android settings") }
            }
        }
        item {
            Section("Diagnostics") { OutlinedButton({ diagnostics = true }) { Text("Error log dekho") } }
        }
    }
    if (wipe) Confirm("Sab delete?", "Saari chats aur unki files hamesha ke liye hat jayengi.", { wipe = false }) {
        app.db.chats("").forEach { deleteChat(app, it.id) }
        open("")
    }
    if (diagnostics) {
        var log by remember { mutableStateOf(Diag.read()) }
        AlertDialog({ diagnostics = false },
            title = { Text("Diagnostics") },
            text = { SelectionContainer { Text(log.ifEmpty { "Koi error nahi" }.takeLast(6000), fontSize = 11.sp, modifier = Modifier.verticalScroll(rememberScrollState())) } },
            confirmButton = { TextButton({ share(context, log.takeLast(20000)) }) { Text("Share") } },
            dismissButton = { Row { TextButton({ Diag.clear(); log = "" }) { Text("Clear") }; TextButton({ diagnostics = false }) { Text("Close") } } })
    }
}

@Composable
fun PluginsScreen(app: AgentApp, back: () -> Unit) {
    LazyColumn(Modifier.fillMaxSize()) {
        item { TopBar("Plugins", back) }
        item { McpSection(app) }
        item { GitHubSection(app) }
    }
}

@Composable
private fun McpSection(app: AgentApp) {
    val servers by app.mcp.servers.collectAsState()
    val states by app.mcp.states.collectAsState()
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    fun connect(s: McpServer) { scope.launch(Dispatchers.IO) { app.mcp.connect(s) } }

    Section("MCP") {
        Small("Model Context Protocol servers (Streamable HTTP). Tool chalne se pehle Allow poocha jata hai.")
        servers.forEach { s ->
            val state = states[s.id] ?: McpState()
            var logs by remember { mutableStateOf(false) }
            HorizontalDivider()
            Text("${s.name} — ${state.status}", fontSize = 14.sp)
            Small(s.url)
            Toggle("Enabled", s.enabled) { app.mcp.update(s.copy(enabled = it)); if (!it) app.mcp.disconnect(s.id) }
            Toggle("Bina pooche tools chalao", s.autoAllow) { app.mcp.update(s.copy(autoAllow = it)) }
            state.tools.forEach { t ->
                val tool = t.getString("name")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tool, fontSize = 13.sp)
                        Small(t.optString("description").take(160))
                    }
                    Checkbox(tool !in s.disabledTools, { on -> app.mcp.update(s.copy(disabledTools = if (on) s.disabledTools - tool else s.disabledTools + tool)) })
                }
            }
            Row {
                TextButton({ connect(s) }) { Text("Reconnect") }
                TextButton({ app.mcp.disconnect(s.id) }) { Text("Disconnect") }
                TextButton({ logs = !logs }) { Text("Logs") }
                TextButton({ app.mcp.remove(s.id) }) { Text("Remove") }
            }
            if (logs) SelectionContainer { Small(state.log.joinToString("\n").ifEmpty { "Koi log nahi" }) }
        }
        HorizontalDivider()
        OutlinedTextField(name, { name = it }, label = { Text("Server name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(url, { url = it }, label = { Text("Server URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(token, { token = it }, label = { Text("Auth token (optional)") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        Button({
            runCatching { app.mcp.add(name, url, token) }
                .onSuccess { connect(it); name = ""; url = ""; token = ""; error = "" }
                .onFailure { error = it.message ?: "Error" }
        }) { Text("Add server") }
        if (error.isNotEmpty()) Small(error)
    }
}

@Composable
private fun GitHubSection(app: AgentApp) {
    val scope = rememberCoroutineScope()
    val links = LocalUriHandler.current
    val prefs = app.generator.prefs
    var connected by remember { mutableStateOf(app.secrets.get("github") != null) }
    var account by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var clientId by rememberSaveable { mutableStateOf(prefs.getString("githubClient", "").orEmpty()) }
    var private by remember { mutableStateOf(false) }
    var tools by remember { mutableStateOf(prefs.getBoolean("githubTools", true)) }
    var browser by remember { mutableStateOf(false) }
    val github = remember { GitHub({ app.secrets.get("github") }) }

    suspend fun <T> io(block: () -> T): Result<T> = withContext(Dispatchers.IO) { runCatching(block) }
    fun check() {
        scope.launch {
            io { github.user() }.onSuccess { account = it; connected = true; status = "" }.onFailure { status = it.message ?: "Fail" }
        }
    }
    LaunchedEffect(connected) { if (connected) check() }

    Section("GitHub") {
        if (connected) {
            Small("Connected: ${account.ifEmpty { "checking…" }}")
            Small("Tools: repos, files, search, issues, pull requests, commits, issue banana (Allow ke baad)")
            Toggle("Agent GitHub tools use kare", tools) { tools = it; prefs.edit().putBoolean("githubTools", it).apply() }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ browser = true }) { Text("Repositories") }
                OutlinedButton({ app.secrets.put("github", null); connected = false; account = "" }) { Text("Disconnect") }
            }
        } else {
            Small("Tarika 1: fine-grained token (read-only access sabse safe)")
            OutlinedTextField(token, { token = it }, label = { Text("Token") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            Button(enabled = token.isNotBlank(), onClick = { app.secrets.put("github", token.trim()); token = ""; connected = app.secrets.get("github") != null }) { Text("Connect") }
            HorizontalDivider()
            Small("Tarika 2: device login (GitHub OAuth App ka Client ID chahiye, Device Flow ON)")
            OutlinedTextField(clientId, { clientId = it; prefs.edit().putString("githubClient", it.trim()).apply() },
                label = { Text("Client ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Toggle("Private repos bhi (repo scope, write access bhi milta hai)", private) { private = it }
            OutlinedButton(enabled = clientId.isNotBlank(), onClick = {
                scope.launch {
                    val start = io { GitHub.deviceStart(clientId.trim(), if (private) "repo" else "") }.getOrElse { status = it.message ?: "Fail"; return@launch }
                    if (!start.has("device_code")) { status = start.optString("error_description", "Device flow start nahi hua"); return@launch }
                    status = "Code: ${start.getString("user_code")}\nKhulne wale page par ye code dalo"
                    runCatching { links.openUri(start.getString("verification_uri")) }
                    var wait = start.optInt("interval", 5)
                    val end = System.currentTimeMillis() + start.optInt("expires_in", 900) * 1000L
                    while (System.currentTimeMillis() < end) {
                        delay(wait * 1000L)
                        val poll = io { GitHub.devicePoll(clientId.trim(), start.getString("device_code")) }.getOrNull() ?: continue
                        if (poll.has("access_token")) { app.secrets.put("github", poll.getString("access_token")); connected = true; status = ""; return@launch }
                        when (poll.optString("error")) {
                            "authorization_pending" -> {}
                            "slow_down" -> wait += 5
                            else -> { status = poll.optString("error_description", "Login fail"); return@launch }
                        }
                    }
                    status = "Code expire ho gaya"
                }
            }) { Text("Login with code") }
        }
        if (status.isNotEmpty()) SelectionContainer { Small(status) }
    }
    if (browser) RepoBrowser(github) { browser = false }
}

@Composable
private fun RepoBrowser(github: GitHub, close: () -> Unit) {
    var repo by remember { mutableStateOf<String?>(null) }
    var path by remember { mutableStateOf("") }
    val content by produceState<Result<Pair<List<Pair<String, Boolean>>?, String?>>?>(null, repo, path) {
        value = null
        value = withContext(Dispatchers.IO) {
            runCatching { repo?.let { github.browse(it, path) } ?: (github.repos().map { it to true } to null) }
        }
    }
    AlertDialog(close,
        title = { Text(repo?.let { "$it/$path" } ?: "Repositories", fontSize = 14.sp) },
        confirmButton = { TextButton(close) { Text("Close") } },
        dismissButton = {
            if (repo != null) TextButton({ if (path.isEmpty()) repo = null else path = path.substringBeforeLast('/', "") }) { Text("Back") }
        },
        text = {
            val result = content
            when {
                result == null -> CircularProgressIndicator()
                result.isFailure -> Text(result.exceptionOrNull()?.message ?: "Fail")
                else -> {
                    val (dir, file) = result.getOrThrow()
                    if (dir != null) LazyColumn(Modifier.heightIn(max = 420.dp)) {
                        items(dir) { (name, folder) ->
                            Text((if (folder) "▸ " else "   ") + name.substringAfterLast(if (repo == null) '\u0000' else '/'), fontSize = 13.sp,
                                modifier = Modifier.fillMaxWidth().clickable { if (repo == null) repo = name else path = name }.padding(vertical = 8.dp))
                        }
                    } else SelectionContainer { Text(file.orEmpty().take(20000), fontSize = 11.sp, modifier = Modifier.verticalScroll(rememberScrollState())) }
                }
            }
        })
}

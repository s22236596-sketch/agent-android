package com.agent.app

import android.Manifest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

private val Background = Color(0xFF1E1E20)
private val CardColor = Color(0xFF2A2A2D)
private val Line = Color(0xFF3A3A3D)
private val Dim = Color(0xFF9A9A9F)
private val Colors = darkColorScheme(
    background = Background, surface = Background, surfaceContainer = CardColor,
    primary = Color(0xFFD9D9DE), onPrimary = Color(0xFF1E1E20),
    onBackground = Color(0xFFECECEF), onSurface = Color(0xFFECECEF), outline = Line,
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as AgentApp
        setContent {
            MaterialTheme(colorScheme = Colors) {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.safeDrawingPadding()) { Root(app) }
                }
            }
        }
    }
}

private enum class Screen { CHAT, HISTORY, SETTINGS }

@Composable
private fun Root(app: AgentApp) {
    var screen by rememberSaveable { mutableStateOf(Screen.CHAT) }
    // Empty string means a new chat that has no database row yet.
    var chatId by rememberSaveable { mutableStateOf(app.generator.prefs.getString("lastChat", "")!!) }
    fun open(id: String) {
        chatId = id
        app.generator.prefs.edit().putString("lastChat", id).apply()
        screen = Screen.CHAT
    }
    BackHandler(screen != Screen.CHAT) { screen = Screen.CHAT }
    when (screen) {
        Screen.CHAT -> ChatScreen(app, chatId, ::open) { screen = it }
        Screen.HISTORY -> History(app, chatId, ::open) { screen = Screen.CHAT }
        Screen.SETTINGS -> Settings(app) { screen = Screen.CHAT }
    }
}

@Composable
private fun TopBar(title: String, onBack: (() -> Unit)? = null, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back") }
        Text(title, fontSize = 18.sp, modifier = Modifier.weight(1f).padding(start = 8.dp))
        action()
    }
}

private fun copyAttachment(app: AgentApp, uri: Uri): Pair<String, String> {
    val name = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "file.txt"
    val extension = name.substringAfterLast('.', "").lowercase()
    require(extension in setOf("txt", "md", "csv", "json", "xml", "log", "kt", "java", "py", "js", "html", "css", "sh", "gradle", "kts")) {
        "Abhi sirf text/code files padh sakta hoon"
    }
    val dir = File(app.filesDir, "attachments").apply { mkdirs() }
    val target = File(dir, UUID.randomUUID().toString())
    app.contentResolver.openInputStream(uri)!!.use { input ->
        target.outputStream().use { out ->
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (total > 1_000_000) { out.close(); target.delete(); error("File 1 MB se badi hai") }
                out.write(buffer, 0, n)
            }
        }
    }
    return target.absolutePath to name
}

@Composable
private fun ChatScreen(app: AgentApp, chatId: String, open: (String) -> Unit, go: (Screen) -> Unit) {
    val version by app.db.version.collectAsState()
    val llm by app.llm.state.collectAsState()
    val messages = remember(version, chatId) { if (chatId.isEmpty()) emptyList() else app.db.messages(chatId) }
    val list = rememberLazyListState()
    var menu by remember { mutableStateOf(false) }
    var plus by remember { mutableStateOf(false) }
    var draft by rememberSaveable(chatId) { mutableStateOf("") }
    var attachPath by rememberSaveable(chatId) { mutableStateOf<String?>(null) }
    var attachName by rememberSaveable(chatId) { mutableStateOf<String?>(null) }
    var thinking by remember { mutableStateOf(app.generator.prefs.getBoolean("thinking", false)) }
    var error by remember(chatId) { mutableStateOf<String?>(null) }
    val running = messages.lastOrNull { it.status == Status.STREAMING || it.status == Status.QUEUED }

    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching { copyAttachment(app, uri) }
            .onSuccess { attachPath = it.first; attachName = it.second; error = null }
            .onFailure { error = it.message }
    }

    // Follow the answer only while the user is already at the bottom.
    LaunchedEffect(chatId) { if (messages.isNotEmpty()) list.scrollToItem(messages.lastIndex, Int.MAX_VALUE / 2) }
    LaunchedEffect(messages.size) { if (messages.isNotEmpty()) list.scrollToItem(messages.lastIndex, Int.MAX_VALUE / 2) }
    LaunchedEffect(messages.lastOrNull()?.text) {
        val last = list.layoutInfo.visibleItemsInfo.lastOrNull() ?: return@LaunchedEffect
        if (last.index == messages.lastIndex && last.offset + last.size - list.layoutInfo.viewportEndOffset < 120) {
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
                }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            items(messages, key = { it.id }) { MessageItem(app, it, llm) }
        }
        error?.let { Text(it, color = Color(0xFFE5877A), fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp)) }
        Surface(color = CardColor, shape = RoundedCornerShape(22.dp), border = BorderStroke(1.dp, Line),
            modifier = Modifier.fillMaxWidth().padding(8.dp)) {
            Column {
                attachName?.let { name ->
                    Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(name, fontSize = 13.sp, color = Dim, maxLines = 1, modifier = Modifier.weight(1f))
                        IconButton(onClick = { attachPath = null; attachName = null }) { Icon(Icons.Default.Close, "Remove") }
                    }
                }
                Row(Modifier.padding(4.dp), verticalAlignment = Alignment.Bottom) {
                    Box {
                        IconButton(onClick = { plus = true }) { Icon(Icons.Default.Add, "Add") }
                        DropdownMenu(plus, { plus = false }) {
                            DropdownMenuItem({ Text("Text / code file") }, { plus = false; pick.launch(arrayOf("*/*")) })
                            DropdownMenuItem({ Text("Thinking mode: " + if (thinking) "ON" else "OFF") }, {
                                thinking = !thinking
                                app.generator.prefs.edit().putBoolean("thinking", thinking).apply()
                            })
                            DropdownMenuItem({ Text("Model & GPU") }, { plus = false; go(Screen.SETTINGS) })
                        }
                    }
                    BasicTextField(
                        value = draft, onValueChange = { draft = it }, maxLines = 6,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = Colors.onSurface),
                        cursorBrush = SolidColor(Colors.onSurface),
                        modifier = Modifier.weight(1f).padding(vertical = 12.dp, horizontal = 4.dp),
                        decorationBox = { field -> Box { if (draft.isEmpty()) Text("Message Agent...", color = Dim); field() } },
                    )
                    if (running != null && draft.isBlank()) {
                        IconButton(onClick = { app.generator.stop(running.id) }) { Icon(Icons.Default.Stop, "Stop") }
                    } else {
                        IconButton(enabled = draft.isNotBlank() && running == null, onClick = {
                            if (Build.VERSION.SDK_INT >= 33) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
                            val id = chatId.ifEmpty { app.db.createChat(draft) }
                            app.generator.send(id, draft.trim(), attachPath, attachName)
                            draft = ""; attachPath = null; attachName = null
                            open(id)
                        }) { Icon(Icons.Default.ArrowUpward, "Send") }
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageItem(app: AgentApp, m: Msg, llm: LlmState) {
    if (m.role == "user") {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Surface(color = CardColor, shape = RoundedCornerShape(16.dp), modifier = Modifier.widthIn(max = 320.dp)) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    m.attachName?.let { Text("📄 $it", fontSize = 12.sp, color = Dim) }
                    Markdown(m.text)
                }
            }
        }
        return
    }
    Column(Modifier.fillMaxWidth()) {
        if (m.text.isNotEmpty()) Markdown(m.text)
        val note = when (m.status) {
            Status.QUEUED -> "Queue mein hai…"
            Status.STREAMING -> when {
                llm.loading -> "Model load ho raha hai…"
                m.text.isEmpty() -> "Soch raha hai…"
                else -> null
            }
            Status.FAILED -> "Fail: ${m.error}"
            Status.CANCELLED -> "Roka gaya"
            Status.INTERRUPTED -> "Adhoora reh gaya (app band ho gayi thi)"
            Status.DONE -> m.backend
        }
        note?.let { Text(it, fontSize = 12.sp, color = Dim) }
        if (m.status == Status.FAILED || m.status == Status.CANCELLED || m.status == Status.INTERRUPTED) {
            TextButton(onClick = { app.generator.retry(m.id) }) { Text("Retry") }
        }
    }
}

@Composable
private fun History(app: AgentApp, currentId: String, open: (String) -> Unit, back: () -> Unit) {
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
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete chat?") },
            text = { Text(chat.title) },
            confirmButton = {
                TextButton(onClick = {
                    val messages = app.db.messages(chat.id)
                    messages.forEach { app.generator.stop(it.id) }
                    messages.mapNotNull { it.attachPath }.forEach { File(it).delete() }
                    app.db.delete(chat.id)
                    deleting = null
                    if (chat.id == currentId) open("")
                }) { Text("Delete") }
            },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Settings(app: AgentApp, back: () -> Unit) {
    val context = LocalContext.current
    val prefs = app.generator.prefs
    val llm by app.llm.state.collectAsState()
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("") }
    var gpu by remember { mutableStateOf(prefs.getBoolean("gpu", true)) }
    var verifying by remember { mutableStateOf(false) }
    val installed = remember(tick) { app.models.installed() }
    val selected = prefs.getString("model", null) ?: installed.firstOrNull()?.name
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            status = "Import ho raha hai…"
            status = runCatching { app.models.import(uri) }.getOrElse { it.message ?: "Import failed" }
            tick++
        }
    }
    LaunchedEffect(Unit) { while (true) { delay(1000); tick++ } }

    LazyColumn(Modifier.fillMaxSize()) {
        item { TopBar("Settings", back) }
        item {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Local model", fontSize = 16.sp)
                Text(
                    "Status: " + when {
                        llm.loading -> "loading ${llm.model}"
                        llm.model != null -> "${llm.model} on ${llm.backend}"
                        else -> "not loaded"
                    } + (llm.note?.let { "\n$it" } ?: ""), color = Dim, fontSize = 13.sp,
                )
                installed.forEach { file ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(file.name == selected, {
                            prefs.edit().putString("model", file.name).apply()
                            if (!app.generator.busy) app.llm.unload()
                            tick++
                        })
                        Text("${file.name}  •  ${file.length() / 1_000_000} MB", fontSize = 13.sp)
                    }
                }
                CATALOG.filter { spec -> installed.none { it.name == spec.file } }.forEach { spec ->
                    val progress = remember(tick) { app.models.progress(spec) }
                    Text(spec.label + (progress?.let { " — $it" } ?: ""), fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                }
                OutlinedButton(onClick = { importer.launch(arrayOf("*/*")) }) { Text("Import .litertlm file") }
                if (status.isNotEmpty()) Text(status, color = Dim, fontSize = 13.sp)
                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("GPU try karo (fail ho to CPU)", modifier = Modifier.weight(1f))
                    Switch(gpu, {
                        gpu = it
                        prefs.edit().putBoolean("gpu", it).apply()
                        if (!app.generator.busy) app.llm.unload()
                    })
                }
                Text("Free storage: ${context.filesDir.usableSpace / 1_000_000_000} GB", color = Dim, fontSize = 13.sp)
            }
        }
    }
}

package com.agent.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings as SystemSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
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
    val activeChats by app.generator.activeChats.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var renaming by remember { mutableStateOf<Chat?>(null) }
    var deleting by remember { mutableStateOf<Chat?>(null) }
    val chats = remember(version, query) { app.db.chats(query) }
    Column(Modifier.fillMaxSize()) {
        TopBar("Chat History", back, subtitle = { Text("${chats.size} chats", fontSize = 11.sp, color = Dim) })
        OutlinedTextField(
            query,
            { query = it },
            placeholder = { Text("Search") },
            leadingIcon = { Icon(Icons.Default.Search, null, tint = Dim, modifier = Modifier.size(18.dp)) },
            trailingIcon = {
                if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Default.Close, "Clear", tint = Dim, modifier = Modifier.size(16.dp)) }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        )
        if (chats.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("Koi chat nahi mili", color = Dim, fontSize = 14.sp)
            }
        } else {
            LazyColumn(
                Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(chats, key = { it.id }) { chat ->
                    val isRunning = chat.id in activeChats
                    val isCurrent = chat.id == currentId
                    Surface(
                        color = if (isCurrent) SurfaceHigh else CardColor,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, if (isRunning) AccentAmber.copy(alpha = 0.5f) else if (isCurrent) Color(0xFF4A4A54) else Line),
                        modifier = Modifier.fillMaxWidth().clickable { open(chat.id) },
                    ) {
                        Row(
                            Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(32.dp).background(
                                    (if (isRunning) AccentAmber else AccentBlue).copy(alpha = 0.14f),
                                    RoundedCornerShape(10.dp),
                                ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (isRunning) PulseDot(AccentAmber, active = true, size = 7.dp)
                                else Icon(Icons.AutoMirrored.Filled.Chat, null, tint = AccentBlue, modifier = Modifier.size(15.dp))
                            }
                            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                                Text(chat.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                if (isRunning) Text("Generating in background…", fontSize = 11.sp, color = AccentAmber)
                            }
                            IconButton(onClick = { renaming = chat }, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Default.Edit, "Rename", tint = Dim, modifier = Modifier.size(17.dp))
                            }
                            IconButton(onClick = { deleting = chat }, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Default.Delete, "Delete", tint = AccentRed.copy(alpha = 0.8f), modifier = Modifier.size(17.dp))
                            }
                        }
                    }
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
            confirmButton = {
                TextButton(enabled = title.isNotBlank(), onClick = { app.db.rename(chat.id, title.trim()); renaming = null }) { Text("Save") }
            },
            dismissButton = { TextButton({ renaming = null }) { Text("Cancel") } },
        )
    }
    deleting?.let { chat ->
        Confirm("Delete chat?", chat.title, { deleting = null }) {
            deleteChat(app, chat.id)
            if (chat.id == currentId) open("")
            app.postNotice("Chat deleted", NoticeKind.INFO)
        }
    }
}

@Composable
private fun Confirm(title: String, text: String, close: () -> Unit, yes: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = { close(); yes() }) { Text("Haan", color = AccentRed) }
        },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}

@Composable
private fun Section(title: String, badge: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        color = CardColor,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, Line),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).animateContentSize(spring(stiffness = Spring.StiffnessMediumLow)),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                badge?.invoke()
            }
            content()
        }
    }
}

@Composable
private fun Toggle(label: String, subtitle: String? = null, value: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { change(!value) }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 14.sp)
            if (subtitle != null) Text(subtitle, fontSize = 11.sp, color = Dim)
        }
        Switch(value, change)
    }
}

@Composable
private fun Small(text: String, color: Color = Dim) = Text(text, color = color, fontSize = 12.sp)

private fun folderSize(f: File?): Long = f?.walkTopDown()?.filter { it.isFile }?.sumOf { it.length() } ?: 0

@Composable
fun SettingsScreen(app: AgentApp, chatId: String, open: (String) -> Unit, back: () -> Unit) {
    val context = LocalContext.current
    val prefs = app.generator.prefs
    val llm by app.llm.state.collectAsState()
    val importProg by app.models.importProgress.collectAsState()
    val diagCount by Diag.count.collectAsState()
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("") }
    var verifying by remember { mutableStateOf(false) }
    var diagnostics by remember { mutableStateOf(false) }
    var wipe by remember { mutableStateOf(false) }
    var deletingModel by remember { mutableStateOf<File?>(null) }

    val installed = remember(tick, importProg) { app.models.installed() }
    val selected = app.selectedModel ?: installed.firstOrNull()?.name
    val freeMb = remember(tick) { app.llm.availableMb() }
    val totalMb = remember { app.llm.totalMb().coerceAtLeast(1L) }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            status = "Import shuru ho raha hai…"
            runCatching { app.models.import(uri) }
                .onSuccess { msg ->
                    status = msg
                    app.postNotice(msg, NoticeKind.SUCCESS)
                }
                .onFailure { err ->
                    status = err.message ?: "Import failed"
                    app.postNotice(status, NoticeKind.ERROR)
                }
            tick++
        }
    }

    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }

    LaunchedEffect(Unit) {
        while (true) {
            delay(1500)
            tick++
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { TopBar("Settings", back) }

        item {
            Section(
                "AI & Models",
                badge = {
                    when {
                        llm.loading -> StatusPill("Loading…", AccentAmber, pulsing = true)
                        llm.model != null -> StatusPill("${llm.backend} • Loaded", AccentGreen, pulsing = true)
                        else -> StatusPill("Unloaded", Dim)
                    }
                },
            ) {
                Small("Provider: Local LiteRT-LM (offline). Online providers excluded.")

                // Live memory & model card.
                Surface(color = SurfaceSoft, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, Line)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            when {
                                llm.loading -> "Loading ${llm.model}…"
                                llm.model != null -> llm.model!!
                                else -> "No model loaded in RAM"
                            },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        if (llm.model != null) {
                            Small(
                                "Backend: ${llm.backend} • Context: ${llm.maxTokens / 1024}K • " +
                                    "Photo: ${if (llm.vision) "ON" else "OFF"} • Audio: ${if (llm.audio) "ON" else "OFF"} • Model ~${llm.usedMb} MB"
                            )
                        }
                        llm.note?.let { Small(it, AccentAmber) }
                        val usedFrac = ((totalMb - freeMb).toFloat() / totalMb).coerceIn(0f, 1f)
                        LinearProgressIndicator(
                            progress = { usedFrac },
                            modifier = Modifier.fillMaxWidth().height(5.dp),
                            color = if (freeMb < 1000) AccentRed else AccentBlue,
                            trackColor = SurfaceHigh,
                        )
                        Small("RAM free: $freeMb MB / $totalMb MB")
                    }
                }

                // Live import progress bar for .litertlm files.
                importProg?.let { p ->
                    Surface(color = AccentBlue.copy(alpha = 0.12f), shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, AccentBlue.copy(alpha = 0.35f))) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Importing ${p.name}…", fontSize = 13.sp, color = AccentBlue, fontWeight = FontWeight.Medium)
                            if (p.fraction >= 0f) {
                                LinearProgressIndicator(progress = { p.fraction }, modifier = Modifier.fillMaxWidth(), color = AccentBlue, trackColor = SurfaceHigh)
                                Small("${(p.fraction * 100).toInt()}% • ${sizeText(p.copied)} / ${sizeText(p.total)}")
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = AccentBlue, trackColor = SurfaceHigh)
                                Small("Copied ${sizeText(p.copied)}")
                            }
                        }
                    }
                }

                // Installed model cards with explicit Load / Unload / Delete options!
                installed.forEach { file ->
                    val isSelected = file.name == selected
                    val isLoaded = llm.model == file.name && !llm.loading
                    val isImported = app.models.isImported(file)
                    Surface(
                        color = if (isLoaded) AccentGreen.copy(alpha = 0.08f) else SurfaceSoft,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, if (isLoaded) AccentGreen.copy(alpha = 0.45f) else if (isSelected) Color(0xFF555562) else Line),
                    ) {
                        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = {
                                        app.setModelPref(file.name)
                                        if (!app.generator.busy && llm.model != null && llm.model != file.name) {
                                            app.llm.unload()
                                            app.postNotice("Switched to ${file.name}", NoticeKind.INFO)
                                        }
                                        tick++
                                    },
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(file.name, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Small("${sizeText(file.length())} • ${if (isImported) "Imported" else "Catalog"}")
                                        if (isLoaded) StatusPill("LOADED", AccentGreen, pulsing = true)
                                    }
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (isLoaded) {
                                    OutlinedButton(
                                        onClick = {
                                            if (app.generator.busy) {
                                                app.postNotice("Jawab chal raha hai, pehle stop karo", NoticeKind.WARNING)
                                            } else {
                                                app.llm.unload()
                                                app.postNotice("${file.name} unloaded from RAM", NoticeKind.INFO)
                                                tick++
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = PaddingValues(vertical = 6.dp),
                                    ) {
                                        Icon(Icons.Default.Eject, null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text("Unload", fontSize = 12.sp)
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = {
                                            if (app.generator.busy) {
                                                app.postNotice("Jawab chal raha hai, baad mein load karo", NoticeKind.WARNING)
                                            } else {
                                                app.setModelPref(file.name)
                                                scope.launch {
                                                    status = "Loading ${file.name}…"
                                                    runCatching { app.llm.load(file, app.gpuEnabled, app.contextTokens) }
                                                        .onSuccess {
                                                            val s = app.llm.state.value
                                                            status = "Loaded (${s.backend}, ${s.maxTokens / 1024}K)"
                                                            app.postNotice(status, NoticeKind.SUCCESS)
                                                        }
                                                        .onFailure {
                                                            status = it.message ?: "Load fail"
                                                            app.postNotice(status, NoticeKind.ERROR)
                                                        }
                                                    tick++
                                                }
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = PaddingValues(vertical = 6.dp),
                                    ) {
                                        Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text("Load", fontSize = 12.sp)
                                    }
                                }
                                OutlinedButton(
                                    onClick = {
                                        if (app.generator.busy && llm.model == file.name) {
                                            app.postNotice("Model abhi chal raha hai, pehle stop karo", NoticeKind.WARNING)
                                        } else {
                                            deletingModel = file
                                        }
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, AccentRed.copy(alpha = 0.45f)),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Icon(Icons.Default.Delete, "Delete model", tint = AccentRed, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Delete", fontSize = 12.sp, color = AccentRed)
                                }
                            }
                        }
                    }
                }

                // Catalog downloads with progress bars.
                CATALOG.filter { spec -> installed.none { it.name == spec.file } }.forEach { spec ->
                    val progress = remember(tick) { app.models.progress(spec) }
                    val frac = remember(tick) { app.models.progressFraction(spec) }
                    Surface(color = SurfaceSoft, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, Line)) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(spec.label, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                    Small("${spec.sizeLabel} • ${spec.capabilities}")
                                }
                            }
                            if (progress != null && progress != "ready-to-verify" && frac != null) {
                                LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth(), color = AccentBlue, trackColor = SurfaceHigh)
                            }
                            if (progress != null) Small(progress, if (progress.startsWith("failed")) AccentRed else AccentBlue)
                            when (progress) {
                                null -> Button(onClick = { app.models.download(spec); tick++ }, shape = RoundedCornerShape(10.dp)) {
                                    Icon(Icons.Default.Download, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Download")
                                }
                                "ready-to-verify" -> Button(
                                    enabled = !verifying,
                                    shape = RoundedCornerShape(10.dp),
                                    onClick = {
                                        verifying = true
                                        scope.launch {
                                            status = "SHA-256 checksum check ho raha hai…"
                                            status = runCatching { app.models.verify(spec) }.getOrElse { "Verify failed: ${it.message}" }
                                            app.postNotice(status, if (status.contains("verified", true)) NoticeKind.SUCCESS else NoticeKind.WARNING)
                                            verifying = false
                                            tick++
                                        }
                                    },
                                ) { Text("Verify & install") }
                                else -> OutlinedButton(onClick = { app.models.cancel(spec); tick++ }, shape = RoundedCornerShape(10.dp)) { Text("Cancel") }
                            }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        enabled = importProg == null,
                        onClick = { importer.launch(arrayOf("*/*")) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Default.FileUpload, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Import")
                    }
                    OutlinedButton(
                        onClick = {
                            if (app.generator.busy) app.postNotice("Jawab chal raha hai", NoticeKind.WARNING)
                            else {
                                app.llm.unload()
                                app.postNotice("RAM se model unload ho gaya", NoticeKind.INFO)
                                tick++
                            }
                        },
                        enabled = llm.model != null && !llm.loading,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Default.Eject, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Unload")
                    }
                }

                if (status.isNotEmpty()) Small(status, AccentBlue)

                HorizontalDivider(color = Line.copy(alpha = 0.6f))
                Toggle("GPU try karo", "Fail ho ya RAM kam ho to automatic CPU fallback", app.gpuEnabled) {
                    app.setBoolPref("gpu", it)
                    if (!app.generator.busy) app.llm.unload()
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Context window (Project ZIP / long chat)", fontSize = 14.sp)
                    Small("4K safe hai. 8K–16K zyada RAM leta hai (8–12 GB phones ke liye best). Fail hone par auto 4K fallback.")
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CONTEXT_OPTIONS.forEach { tokens ->
                            FilterChip(
                                selected = app.contextTokens == tokens,
                                onClick = {
                                    app.setIntPref("contextTokens", tokens)
                                    if (!app.generator.busy && llm.model != null && llm.maxTokens != tokens) {
                                        app.llm.unload()
                                        app.postNotice("Context ${tokens / 1024}K set — next turn reload hoga", NoticeKind.INFO)
                                    }
                                },
                                label = { Text("${tokens / 1024}K") },
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Effort default", fontSize = 14.sp, modifier = Modifier.weight(1f))
                    Effort.entries.forEach { e ->
                        FilterChip(
                            app.effortLevel == e,
                            { app.setEffortPref(e) },
                            { Text(e.label, fontSize = 12.sp) },
                            Modifier.padding(start = 4.dp),
                        )
                    }
                }
            }
        }

        item {
            Section("Web Search") {
                Toggle("Web search ON", "ChatGPT-style favicon + short source pills", app.webEnabled) {
                    app.setBoolPref("web", it)
                }
                var searx by remember { mutableStateOf(prefs.getString("searx", "").orEmpty()) }
                OutlinedTextField(
                    searx,
                    { searx = it; prefs.edit().putString("searx", it.trim()).apply() },
                    label = { Text("SearXNG URL (optional)") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Small("Providers: SearXNG (optional), DuckDuckGo, Wikipedia. Images: Wikimedia Commons.")
                var timeout by remember { mutableFloatStateOf(prefs.getInt("timeout", 15).toFloat()) }
                Small("Timeout: ${timeout.toInt()} s")
                Slider(timeout, { timeout = it }, valueRange = 5f..60f, onValueChangeFinished = { prefs.edit().putInt("timeout", timeout.toInt()).apply() })
                Toggle("Fail hone par retry", null, run { tick; prefs.getInt("retries", 1) > 0 }) {
                    prefs.edit().putInt("retries", if (it) 1 else 0).apply()
                    tick++
                }
            }
        }

        item {
            Section("Chat & Background") {
                Toggle("Thinking mode", "Reply se pehle reasoning enabled", app.thinkingEnabled) { app.setBoolPref("thinking", it) }
                Toggle("Token count dikhao", "tok/s & backend pill on replies", app.showTokens) { app.setBoolPref("showTokens", it) }
                Toggle("Background notifications", "Answer ready, errors aur approvals notify karo", app.bgNotifications) {
                    app.setBoolPref("bgNotifications", it)
                }
                OutlinedButton(
                    { wipe = true },
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, AccentRed.copy(alpha = 0.45f)),
                ) { Text("Saari chat history delete karo", color = AccentRed) }
            }
        }

        item {
            Section("Appearance") {
                Small("Font size (${(Appearance.scale * 100).toInt()}%)")
                Slider(
                    Appearance.scale,
                    { Appearance.scale = it },
                    valueRange = 0.85f..1.4f,
                    onValueChangeFinished = { prefs.edit().putFloat("fontScale", Appearance.scale).apply(); app.syncPrefs() },
                )
                Small("Text spacing (${"%.2f".format(Appearance.spacing)})")
                Slider(
                    Appearance.spacing,
                    { Appearance.spacing = it },
                    valueRange = 1.2f..1.8f,
                    onValueChangeFinished = { prefs.edit().putFloat("lineSpacing", Appearance.spacing).apply(); app.syncPrefs() },
                )
                Toggle("Animations", "Smooth transitions, pulses, and cards", app.animationsEnabled) {
                    app.setBoolPref("animations", it)
                }
            }
        }

        item {
            Section("Storage") {
                val info = remember(tick / 4) {
                    "Models: ${sizeText(folderSize(app.models.dir))}\n" +
                        "Attachments: ${sizeText(folderSize(Files.dir(context)))}\n" +
                        "Cache: ${sizeText(folderSize(context.cacheDir))}\n" +
                        "Free space: ${sizeText(context.filesDir.usableSpace)}"
                }
                Small(info)
                OutlinedButton(
                    onClick = {
                        if (app.generator.busy) app.postNotice("Jawab chal raha hai", NoticeKind.WARNING)
                        else {
                            app.llm.unload()
                            context.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
                            app.postNotice("Cache cleared", NoticeKind.SUCCESS)
                            tick++
                        }
                    },
                    shape = RoundedCornerShape(10.dp),
                ) { Text("Clear cache") }
            }
        }

        item {
            Section("Permissions") {
                val permRows = buildList {
                    add(Triple("Camera", Manifest.permission.CAMERA, askCamera))
                    add(Triple("Microphone", Manifest.permission.RECORD_AUDIO, askMic))
                    if (Build.VERSION.SDK_INT >= 33) add(Triple("Notifications", Manifest.permission.POST_NOTIFICATIONS, askNotify))
                }
                tick
                permRows.forEach { (name, perm, launcher) ->
                    val ok = ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(name, fontSize = 14.sp)
                            Small(if (ok) "Allowed" else "Not granted yet", if (ok) AccentGreen else Dim)
                        }
                        if (ok) StatusPill("OK", AccentGreen)
                        else OutlinedButton(onClick = { launcher.launch(perm) }, shape = RoundedCornerShape(10.dp)) {
                            Text("Allow", fontSize = 12.sp)
                        }
                    }
                }
                val pm = context.getSystemService(PowerManager::class.java)
                val ignoring = remember(tick) { pm.isIgnoringBatteryOptimizations(context.packageName) }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Background Battery", fontSize = 14.sp)
                        Small(if (ignoring) "Unrestricted (best for background)" else "Optimized (may pause long replies)", if (ignoring) AccentGreen else AccentAmber)
                    }
                    if (!ignoring) OutlinedButton(
                        onClick = {
                            runCatching { context.startActivity(Intent(SystemSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                                .onFailure { openAppSettings(context) }
                        },
                        shape = RoundedCornerShape(10.dp),
                    ) { Text("Open", fontSize = 12.sp) }
                }
                Small("Photos aur files system picker se chalti hain — extra storage permission nahi chahiye.")
                OutlinedButton({ openAppSettings(context) }, shape = RoundedCornerShape(10.dp)) { Text("Android settings") }
            }
        }

        item {
            Section(
                "Diagnostics",
                badge = { if (diagCount > 0) StatusPill("$diagCount logs", AccentRed) else StatusPill("Clean", AccentGreen) },
            ) {
                OutlinedButton({ diagnostics = true }, shape = RoundedCornerShape(10.dp)) { Text("Error log dekho") }
            }
        }
    }

    deletingModel?.let { file ->
        Confirm("Delete model?", "${file.name} (${sizeText(file.length())}) permanently delete ho jayega.", { deletingModel = null }) {
            if (llm.model == file.name) app.llm.unload()
            val ok = app.models.delete(file)
            if (app.selectedModel == file.name) app.setModelPref(app.models.installed().firstOrNull()?.name)
            app.postNotice(if (ok) "Deleted ${file.name}" else "Delete failed", if (ok) NoticeKind.INFO else NoticeKind.ERROR)
            tick++
        }
    }

    if (wipe) Confirm("Sab delete?", "Saari chats aur unki files hamesha ke liye hat jayengi.", { wipe = false }) {
        app.db.chats("").forEach { deleteChat(app, it.id) }
        app.postNotice("Saari history delete ho gayi", NoticeKind.INFO)
        open("")
    }

    if (diagnostics) {
        var log by remember { mutableStateOf(Diag.read()) }
        AlertDialog(
            { diagnostics = false },
            title = { Text("Diagnostics") },
            text = {
                SelectionContainer {
                    Text(
                        log.ifEmpty { "Koi error nahi" }.takeLast(6000),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    )
                }
            },
            confirmButton = { TextButton({ share(context, log.takeLast(20000)) }) { Text("Share") } },
            dismissButton = {
                Row {
                    TextButton({ Diag.clear(); log = "" }) { Text("Clear") }
                    TextButton({ diagnostics = false }) { Text("Close") }
                }
            },
        )
    }
}

@Composable
fun PluginsScreen(app: AgentApp, chatId: String, open: (String) -> Unit, back: () -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { TopBar("Plugins", back, subtitle = { Text("MCP servers & GitHub", fontSize = 11.sp, color = Dim) }) }
        item { McpSection(app) }
        item { GitHubSection(app, chatId, open) }
    }
}

private fun parseHeaderLines(raw: String): Map<String, String> =
    raw.lines().mapNotNull { line ->
        val idx = line.indexOf(':')
        if (idx <= 0) null else line.substring(0, idx).trim() to line.substring(idx + 1).trim()
    }.toMap()

@Composable
private fun McpSection(app: AgentApp) {
    val servers by app.mcp.servers.collectAsState()
    val states by app.mcp.states.collectAsState()
    val scope = rememberCoroutineScope()
    val links = LocalUriHandler.current
    var name by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var headersRaw by rememberSaveable { mutableStateOf("") }
    var editingId by remember { mutableStateOf<String?>(null) }
    var showAddForm by rememberSaveable { mutableStateOf(servers.isEmpty()) }
    var error by remember { mutableStateOf("") }
    var removing by remember { mutableStateOf<McpServer?>(null) }
    var testingTool by remember { mutableStateOf<Pair<McpServer, JSONObject>?>(null) }
    var previewResult by remember { mutableStateOf<Pair<String, String>?>(null) }

    val connectedCount = servers.count { it.enabled && states[it.id]?.phase == McpStatus.CONNECTED }
    val totalTools = app.mcp.totalToolCount()

    fun connect(s: McpServer) {
        scope.launch(Dispatchers.IO) {
            val ok = app.mcp.connect(s)
            val st = app.mcp.states.value[s.id]
            when {
                ok -> app.postNotice("${s.name}: ${st?.tools?.size ?: 0} tools ready", NoticeKind.SUCCESS)
                st?.phase == McpStatus.AUTH_REQUIRED -> app.postNotice("${s.name}: Sign in / token chahiye", NoticeKind.WARNING)
                else -> app.postNotice("${s.name}: ${st?.status ?: "Failed"}", NoticeKind.ERROR)
            }
        }
    }

    Section(
        "MCP",
        badge = {
            if (connectedCount > 0) StatusPill("$connectedCount live • $totalTools tools", AccentGreen, pulsing = true)
            else StatusPill("${servers.size} saved", Dim)
        },
    ) {
        Small("Streamable HTTP MCP (2025 spec): Tools, Resources, Prompts, aur auto OAuth 2.1 + PKCE sign-in. Write actions se pehle Allow poocha jata hai.")

        // 1-tap Presets strip.
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MCP_PRESETS.forEach { preset ->
                Surface(
                    color = SurfaceSoft,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Line),
                    modifier = Modifier.clickable {
                        editingId = null
                        name = preset.title
                        url = preset.url
                        token = if (preset.title.startsWith("GitHub")) app.secrets.get("github").orEmpty() else ""
                        headersRaw = preset.defaultHeaders.entries.joinToString("\n") { "${it.key}: ${it.value}" }
                        showAddForm = true
                        app.postNotice("Preset loaded: ${preset.title}", NoticeKind.INFO)
                    },
                ) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Text(preset.title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text(preset.subtitle, fontSize = 10.sp, color = Dim)
                    }
                }
            }
        }

        if (servers.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { servers.filter { it.enabled }.forEach(::connect) },
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Icons.Default.Refresh, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Refresh all", fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = { editingId = null; showAddForm = !showAddForm },
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(if (showAddForm) Icons.Default.ExpandLess else Icons.Default.Add, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (showAddForm) "Hide form" else "Add server", fontSize = 12.sp)
                }
            }
        }

        servers.forEach { s ->
            val state = states[s.id] ?: McpState()
            var logs by remember { mutableStateOf(false) }
            var tab by remember { mutableIntStateOf(0) }
            val accent = when (state.phase) {
                McpStatus.CONNECTED -> AccentGreen
                McpStatus.CONNECTING -> AccentBlue
                McpStatus.AUTH_REQUIRED -> AccentAmber
                McpStatus.ERROR -> AccentRed
                McpStatus.DISCONNECTED -> Dim
            }

            Surface(
                color = SurfaceSoft,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, if (state.phase == McpStatus.CONNECTED) AccentGreen.copy(alpha = 0.4f) else Line),
                modifier = Modifier.fillMaxWidth().animateContentSize(),
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PulseDot(accent, active = state.phase == McpStatus.CONNECTING || state.phase == McpStatus.CONNECTED, size = 8.dp)
                        Column(Modifier.weight(1f)) {
                            Text(s.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text(s.url, fontSize = 11.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (state.latencyMs > 0) StatusPill("${state.latencyMs}ms", AccentBlue)
                    }
                    Text(
                        state.status + (state.serverInfo?.version?.takeIf { it.isNotBlank() }?.let { " • v$it" } ?: ""),
                        fontSize = 12.sp,
                        color = accent,
                    )

                    // OAuth Sign-In button when server returns 401!
                    AnimatedVisibility(visible = state.phase == McpStatus.AUTH_REQUIRED) {
                        Button(
                            onClick = {
                                scope.launch(Dispatchers.IO) {
                                    app.mcp.startOAuth(s)
                                        .onSuccess { authUrl ->
                                            withContext(Dispatchers.Main) {
                                                runCatching { links.openUri(authUrl) }
                                                    .onFailure { app.postNotice("Browser open nahi hua", NoticeKind.ERROR) }
                                            }
                                        }
                                        .onFailure { err ->
                                            app.postNotice(err.message ?: "OAuth not supported", NoticeKind.WARNING)
                                        }
                                }
                            },
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = AccentAmber, contentColor = Color(0xFF18181B)),
                        ) {
                            Icon(Icons.Default.Login, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Sign in via Browser (OAuth)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    Toggle("Enabled", null, s.enabled) {
                        app.mcp.update(s.copy(enabled = it))
                        if (!it) app.mcp.disconnect(s.id) else connect(s.copy(enabled = true))
                    }
                    Toggle("Bina pooche tools chalao", "Off rakhna zyada safe hai", s.autoAllow) {
                        app.mcp.update(s.copy(autoAllow = it))
                    }

                    // Capability tabs (Tools | Resources | Prompts) when connected!
                    if (state.tools.isNotEmpty() || state.resources.isNotEmpty() || state.prompts.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                            FilterChip(tab == 0, { tab = 0 }, { Text("Tools (${state.tools.size})", fontSize = 11.sp) })
                            FilterChip(tab == 1, { tab = 1 }, { Text("Resources (${state.resources.size})", fontSize = 11.sp) })
                            FilterChip(tab == 2, { tab = 2 }, { Text("Prompts (${state.prompts.size})", fontSize = 11.sp) })
                        }
                        when (tab) {
                            0 -> state.tools.forEach { t ->
                                val toolName = t.getString("name")
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(toolName, fontSize = 12.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium)
                                        Small(t.optString("description").take(140))
                                    }
                                    TextButton(onClick = { testingTool = s to t }) { Text("Try", fontSize = 11.sp) }
                                    Checkbox(toolName !in s.disabledTools, { on ->
                                        app.mcp.update(s.copy(disabledTools = if (on) s.disabledTools - toolName else s.disabledTools + toolName))
                                    })
                                }
                            }
                            1 -> if (state.resources.isEmpty()) Small("Is server mein koi resources nahi hain.") else state.resources.forEach { res ->
                                val uri = res.optString("uri")
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(res.optString("name").ifBlank { uri }, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                        Small(uri)
                                    }
                                    TextButton(onClick = {
                                        scope.launch(Dispatchers.IO) {
                                            val out = app.mcp.readResource(s, uri).getOrElse { "Error: ${it.message}" }
                                            previewResult = uri to out
                                        }
                                    }) { Text("Read", fontSize = 11.sp) }
                                }
                            }
                            2 -> if (state.prompts.isEmpty()) Small("Is server mein koi prompts nahi hain.") else state.prompts.forEach { pr ->
                                val pName = pr.optString("name")
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(pName, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                        Small(pr.optString("description").take(140))
                                    }
                                    TextButton(onClick = {
                                        scope.launch(Dispatchers.IO) {
                                            val out = app.mcp.getPrompt(s, pName).getOrElse { "Error: ${it.message}" }
                                            previewResult = pName to out
                                        }
                                    }) { Text("View", fontSize = 11.sp) }
                                }
                            }
                        }
                    }

                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        TextButton({ connect(s) }) { Text("Reconnect", fontSize = 12.sp) }
                        TextButton({
                            scope.launch(Dispatchers.IO) {
                                app.mcp.ping(s)
                                    .onSuccess { ms -> app.postNotice("${s.name} ping OK ($ms ms)", NoticeKind.SUCCESS) }
                                    .onFailure { app.postNotice("Ping fail: ${it.message}", NoticeKind.ERROR) }
                            }
                        }) { Text("Ping", fontSize = 12.sp) }
                        TextButton({
                            editingId = s.id
                            name = s.name
                            url = s.url
                            token = ""
                            headersRaw = s.headers.entries.joinToString("\n") { "${it.key}: ${it.value}" }
                            showAddForm = true
                        }) { Text("Edit", fontSize = 12.sp) }
                        TextButton({ app.mcp.disconnect(s.id) }) { Text("Disconnect", fontSize = 12.sp) }
                        TextButton({ logs = !logs }) { Text("Logs", fontSize = 12.sp) }
                        TextButton({ removing = s }) { Text("Remove", fontSize = 12.sp, color = AccentRed) }
                    }

                    AnimatedVisibility(visible = logs) {
                        Surface(color = Color(0xFF16161A), shape = RoundedCornerShape(8.dp)) {
                            SelectionContainer {
                                Text(
                                    state.log.joinToString("\n").ifEmpty { "Koi log nahi" },
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = Dim,
                                    modifier = Modifier.fillMaxWidth().padding(8.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        AnimatedVisibility(visible = showAddForm) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HorizontalDivider(color = Line.copy(alpha = 0.6f))
                Text(if (editingId != null) "Edit MCP Server" else "Add MCP Server", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(name, { name = it }, label = { Text("Server name") }, singleLine = true, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(url, { url = it }, label = { Text("Server URL (https://.../mcp)") }, singleLine = true, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    token,
                    { token = it },
                    label = { Text(if (editingId != null) "New token (blank = keep old)" else "Auth token / PAT (optional)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    headersRaw,
                    { headersRaw = it },
                    label = { Text("Custom headers (optional, Key: Value)") },
                    minLines = 1,
                    maxLines = 3,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val hdrs = parseHeaderLines(headersRaw)
                            val editTarget = editingId?.let { id -> servers.firstOrNull { it.id == id } }
                            if (editTarget != null) {
                                runCatching {
                                    val updated = editTarget.copy(name = name, url = url, headers = hdrs)
                                    app.mcp.edit(updated, token.ifBlank { null })
                                    connect(updated)
                                }.onSuccess {
                                    editingId = null; name = ""; url = ""; token = ""; headersRaw = ""; error = ""
                                }.onFailure { error = it.message ?: "Error" }
                            } else {
                                runCatching { app.mcp.add(name, url, token, hdrs) }
                                    .onSuccess { connect(it); name = ""; url = ""; token = ""; headersRaw = ""; error = "" }
                                    .onFailure { error = it.message ?: "Error" }
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                    ) { Text(if (editingId != null) "Save & connect" else "Add & connect") }
                    if (editingId != null) {
                        OutlinedButton({ editingId = null; name = ""; url = ""; token = ""; headersRaw = "" }, shape = RoundedCornerShape(10.dp)) {
                            Text("Cancel")
                        }
                    }
                }
                if (error.isNotEmpty()) Small(error, AccentRed)
            }
        }
    }

    removing?.let { srv ->
        Confirm("Remove MCP server?", "${srv.name} (${srv.url}) hata diya jayega.", { removing = null }) {
            app.mcp.remove(srv.id)
            app.postNotice("Removed ${srv.name}", NoticeKind.INFO)
        }
    }

    testingTool?.let { (srv, toolJson) ->
        var args by remember { mutableStateOf("{}") }
        var result by remember { mutableStateOf<String?>(null) }
        var running by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { testingTool = null },
            title = { Text("Try ${toolJson.getString("name")}", fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Small(toolJson.optString("description"))
                    OutlinedTextField(args, { args = it }, label = { Text("JSON arguments") }, minLines = 2, maxLines = 5, modifier = Modifier.fillMaxWidth())
                    if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
                    result?.let {
                        Surface(color = Color(0xFF16161A), shape = RoundedCornerShape(8.dp)) {
                            SelectionContainer {
                                Text(it.take(3000), fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()).padding(8.dp))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !running, onClick = {
                    running = true
                    scope.launch(Dispatchers.IO) {
                        val out = app.mcp.callDirect(srv, toolJson.getString("name"), args).getOrElse { "Error: ${it.message}" }
                        result = out
                        running = false
                    }
                }) { Text("Run") }
            },
            dismissButton = { TextButton({ testingTool = null }) { Text("Close") } },
        )
    }

    previewResult?.let { (title, body) ->
        AlertDialog(
            onDismissRequest = { previewResult = null },
            title = { Text(title, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                SelectionContainer {
                    Text(body.take(5000), fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()))
                }
            },
            confirmButton = { TextButton({ previewResult = null }) { Text("Close") } },
        )
    }
}

@Composable
private fun GitHubSection(app: AgentApp, chatId: String, open: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val links = LocalUriHandler.current
    val prefs = app.generator.prefs
    var connected by remember { mutableStateOf(app.secrets.get("github") != null) }
    var account by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var clientId by rememberSaveable { mutableStateOf(prefs.getString("githubClient", "").orEmpty()) }
    var private by remember { mutableStateOf(false) }
    var authTab by remember { mutableIntStateOf(0) }
    var browser by remember { mutableStateOf(false) }
    val github = remember { GitHub({ app.secrets.get("github") }) }

    suspend fun <T> io(block: () -> T): Result<T> = withContext(Dispatchers.IO) { runCatching(block) }
    fun check() {
        scope.launch {
            io { github.user() }
                .onSuccess { account = it; connected = true; status = "" }
                .onFailure { status = it.message ?: "Fail" }
        }
    }
    LaunchedEffect(connected) { if (connected) check() }

    Section(
        "GitHub",
        badge = {
            if (connected) StatusPill(if (account.isNotBlank()) "@$account" else "Connected", AccentGreen, pulsing = true)
            else StatusPill("Disconnected", Dim)
        },
    ) {
        if (connected) {
            Small("12 agent tools active: repos, code search, branches, files, issues/PRs, comments, commits, Actions runs, create issue & comment (Allow ke baad).")
            Toggle("Agent GitHub tools use kare", null, app.githubToolsEnabled) {
                app.setBoolPref("githubTools", it)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ browser = true }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) {
                    Icon(Icons.Default.Folder, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Repositories")
                }
                OutlinedButton(
                    onClick = {
                        app.secrets.put("github", null)
                        connected = false
                        account = ""
                        app.postNotice("GitHub disconnected", NoticeKind.INFO)
                    },
                    shape = RoundedCornerShape(10.dp),
                ) { Text("Disconnect") }
            }
            // 1-tap bridge to official GitHub Remote MCP using the same encrypted PAT!
            OutlinedButton(
                onClick = {
                    val existing = app.mcp.servers.value.firstOrNull { "api.githubcopilot.com/mcp" in it.url }
                    if (existing != null) {
                        app.postNotice("GitHub MCP pehle se added hai", NoticeKind.INFO)
                    } else {
                        val pat = app.secrets.get("github").orEmpty()
                        runCatching {
                            app.mcp.add("GitHub Remote MCP", "https://api.githubcopilot.com/mcp/readonly", pat)
                        }.onSuccess { srv ->
                            scope.launch(Dispatchers.IO) { app.mcp.connect(srv) }
                            app.postNotice("GitHub Remote MCP added (read-only)", NoticeKind.SUCCESS)
                        }.onFailure { app.postNotice(it.message ?: "Error", NoticeKind.ERROR) }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
            ) {
                Icon(Icons.Default.Hub, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("1-tap: Official GitHub Remote MCP jodo", fontSize = 12.sp)
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(authTab == 0, { authTab = 0 }, { Text("Token (PAT)") })
                FilterChip(authTab == 1, { authTab = 1 }, { Text("Device Login") })
            }
            if (authTab == 0) {
                Small("Fine-grained Personal Access Token (sabse safe & fast — read-only recommended).")
                OutlinedTextField(
                    token,
                    { token = it },
                    label = { Text("GitHub Token") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    enabled = token.isNotBlank(),
                    shape = RoundedCornerShape(10.dp),
                    onClick = {
                        app.secrets.put("github", token.trim())
                        token = ""
                        connected = app.secrets.get("github") != null
                        app.postNotice("Connecting GitHub…", NoticeKind.INFO)
                    },
                ) { Text("Connect") }
            } else {
                Small("GitHub OAuth App ka Client ID dalo (Device Flow ON hona chahiye). Browser mein code daal ke connect ho jayega.")
                OutlinedTextField(
                    clientId,
                    { clientId = it; prefs.edit().putString("githubClient", it.trim()).apply() },
                    label = { Text("Client ID") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Toggle("Private repos bhi", "repo scope (write access bhi milta hai)", private) { private = it }
                Button(
                    enabled = clientId.isNotBlank(),
                    shape = RoundedCornerShape(10.dp),
                    onClick = {
                        scope.launch {
                            val start = io { GitHub.deviceStart(clientId.trim(), if (private) "repo" else "") }
                                .getOrElse { status = it.message ?: "Fail"; return@launch }
                            if (!start.has("device_code")) {
                                status = start.optString("error_description", "Device flow start nahi hua")
                                return@launch
                            }
                            status = "Code: ${start.getString("user_code")}\nKhulne wale page par ye code dalo"
                            runCatching { links.openUri(start.getString("verification_uri")) }
                            var wait = start.optInt("interval", 5)
                            val end = System.currentTimeMillis() + start.optInt("expires_in", 900) * 1000L
                            while (System.currentTimeMillis() < end) {
                                delay(wait * 1000L)
                                val poll = io { GitHub.devicePoll(clientId.trim(), start.getString("device_code")) }.getOrNull() ?: continue
                                if (poll.has("access_token")) {
                                    app.secrets.put("github", poll.getString("access_token"))
                                    connected = true
                                    status = ""
                                    app.postNotice("GitHub connected!", NoticeKind.SUCCESS)
                                    return@launch
                                }
                                when (poll.optString("error")) {
                                    "authorization_pending" -> {}
                                    "slow_down" -> wait += 5
                                    else -> {
                                        status = poll.optString("error_description", "Login fail")
                                        return@launch
                                    }
                                }
                            }
                            status = "Code expire ho gaya"
                        }
                    },
                ) { Text("Login with code") }
            }
        }
        if (status.isNotEmpty()) SelectionContainer { Small(status, AccentAmber) }
    }
    if (browser) RepoBrowser(app, github, chatId, open) { browser = false }
}

@Composable
private fun RepoBrowser(app: AgentApp, github: GitHub, chatId: String, open: (String) -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    var repo by remember { mutableStateOf<String?>(null) }
    var path by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("") }
    val content by produceState<Result<Pair<List<Pair<String, Boolean>>?, String?>>?>(null, repo, path) {
        value = null
        value = withContext(Dispatchers.IO) {
            runCatching { repo?.let { github.browse(it, path) } ?: (github.repos().map { it to true } to null) }
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = {
            Column {
                Text(repo?.let { "$it${if (path.isNotEmpty()) "/$path" else ""}" } ?: "Repositories", fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (repo == null) {
                    OutlinedTextField(
                        filter,
                        { filter = it },
                        placeholder = { Text("Filter repos…", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    )
                }
            }
        },
        confirmButton = { TextButton(close) { Text("Close") } },
        dismissButton = {
            if (repo != null) {
                TextButton({ if (path.isEmpty()) repo = null else path = path.substringBeforeLast('/', "") }) { Text("Back") }
            }
        },
        text = {
            val result = content
            when {
                result == null -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                result.isFailure -> Text(result.exceptionOrNull()?.message ?: "Fail", color = AccentRed)
                else -> {
                    val (dir, file) = result.getOrThrow()
                    if (dir != null) {
                        val shown = if (repo == null && filter.isNotBlank()) dir.filter { filter.lowercase() in it.first.lowercase() } else dir
                        LazyColumn(Modifier.heightIn(max = 400.dp)) {
                            items(shown) { (name, folder) ->
                                Row(
                                    Modifier.fillMaxWidth().clickable { if (repo == null) repo = name else path = name }.padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        if (folder) Icons.Default.Folder else Icons.Default.Description,
                                        null,
                                        tint = if (folder) AccentAmber else Dim,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        if (repo == null) name else name.substringAfterLast('/'),
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = {
                                    context.getSystemService(ClipboardManager::class.java)
                                        .setPrimaryClip(ClipData.newPlainText(path, file.orEmpty()))
                                    app.postNotice("Copied $path", NoticeKind.SUCCESS)
                                }) { Text("Copy", fontSize = 11.sp) }
                                OutlinedButton(onClick = {
                                    app.drafts[chatId] = "Ye GitHub file dekho ($repo/$path):\n```\n${file.orEmpty().take(3000)}\n```"
                                    close()
                                    open(chatId)
                                }) { Text("Send to chat", fontSize = 11.sp) }
                            }
                            SelectionContainer {
                                Text(
                                    file.orEmpty().take(20000),
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                                )
                            }
                        }
                    }
                }
            }
        },
    )
}

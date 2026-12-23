package com.agent.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings as SystemSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(app: AgentApp, chatId: String, open: (String) -> Unit, go: (Screen) -> Unit) {
    val version by app.db.version.collectAsState()
    val llm by app.llm.state.collectAsState()
    val mcpStates by app.mcp.states.collectAsState()
    val mcpServers by app.mcp.servers.collectAsState()
    val activeChats by app.generator.activeChats.collectAsState()
    val livePhase by app.generator.livePhase.collectAsState()
    val diagCount by Diag.count.collectAsState()
    val messages = remember(version, chatId) { if (chatId.isEmpty()) emptyList() else app.db.messages(chatId) }
    val list = rememberLazyListState()
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    var menu by remember { mutableStateOf(false) }
    var viewing by remember { mutableStateOf<Att?>(null) }
    val animate = app.animationsEnabled

    val connectedMcp = remember(mcpStates, mcpServers) {
        mcpServers.count { it.enabled && mcpStates[it.id]?.phase == McpStatus.CONNECTED }
    }
    val hasInstalledModel = remember(version, app.selectedModel) { app.models.installed().isNotEmpty() }
    val otherRunningChat = activeChats.firstOrNull { it != chatId }

    // Follow the answer only while the user is already at the bottom.
    LaunchedEffect(chatId, messages.size) {
        if (messages.isNotEmpty()) list.scrollToItem(messages.lastIndex, Int.MAX_VALUE / 2)
    }
    LaunchedEffect(messages.lastOrNull()?.text, messages.lastOrNull()?.meta) {
        val last = list.layoutInfo.visibleItemsInfo.lastOrNull() ?: return@LaunchedEffect
        if (last.index == messages.lastIndex && last.offset + last.size - list.layoutInfo.viewportEndOffset < 180) {
            list.scrollToItem(messages.lastIndex, Int.MAX_VALUE / 2)
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
        TopBar(
            title = "AGENT",
            subtitle = {
                val label = when {
                    llm.loading -> "Loading ${llm.model?.substringBefore('.') ?: "model"}…"
                    activeChats.isNotEmpty() && livePhase != null -> livePhase!!
                    llm.model != null -> "${llm.model!!.substringBeforeLast('.').take(22)} • ${llm.backend} • ${llm.maxTokens / 1024}K"
                    hasInstalledModel -> "Model ready (tap send)"
                    else -> "Offline • No model"
                }
                val color = when {
                    llm.loading || activeChats.isNotEmpty() -> AccentAmber
                    llm.model != null -> AccentGreen
                    else -> Dim
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (llm.model != null || llm.loading || activeChats.isNotEmpty()) {
                        PulseDot(color, active = llm.loading || activeChats.isNotEmpty(), size = 5.dp)
                    }
                    Text(label, fontSize = 11.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            },
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                if (connectedMcp > 0) {
                    StatusPill("$connectedMcp MCP", AccentGreen, pulsing = true) { go(Screen.PLUGINS) }
                }
                IconButton(onClick = {
                    // Clear focus before showing the menu. A window-anchored Popup can be
                    // dismissed when Android restores IME focus immediately after a send.
                    focusManager.clearFocus(force = true)
                    keyboardController?.hide()
                    menu = true
                }) {
                    Box {
                        Icon(Icons.Default.Menu, "Menu")
                        if (otherRunningChat != null || diagCount > 0) {
                            Box(
                                Modifier
                                    .size(8.dp)
                                    .align(Alignment.TopEnd)
                                    .offset(x = 2.dp, y = (-2).dp)
                                    .background(if (otherRunningChat != null) AccentAmber else AccentRed, CircleShape)
                            )
                        }
                    }
                }
            }
        }

        // Background generation banner if another chat is running while user views this chat.
        AnimatedVisibility(visible = otherRunningChat != null) {
            otherRunningChat?.let { bgId ->
                Surface(
                    color = AccentAmber.copy(alpha = 0.12f),
                    modifier = Modifier.fillMaxWidth().clickable { open(bgId) },
                ) {
                    Row(
                        Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PulseDot(AccentAmber, active = true, size = 7.dp)
                        Text(
                            "Background: ${livePhase ?: "Jawab ban raha hai…"} (tap to open)",
                            fontSize = 12.sp,
                            color = AccentAmber,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Icon(Icons.Default.ChevronRight, null, tint = AccentAmber, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        if (messages.isEmpty()) {
            EmptyChatState(
                hasModel = hasInstalledModel,
                connectedMcp = connectedMcp,
                onPrompt = { text -> app.drafts[chatId] = text },
                onOpenSettings = { go(Screen.SETTINGS) },
                onOpenPlugins = { go(Screen.PLUGINS) },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        } else {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                state = list,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                items(messages, key = { it.id }) { m ->
                    Box(if (animate) Modifier.animateContentSize(spring(stiffness = Spring.StiffnessMediumLow)) else Modifier) {
                        MessageItem(app, m, llm, animate) { viewing = it }
                    }
                }
            }
        }
        Composer(app, chatId, messages, open, go) { viewing = it }
    }
        // Draw the menu inside the existing Compose window. Unlike Popup and ModalBottomSheet,
        // this overlay stays anchored while Android shows or hides the software keyboard.
        if (menu) {
            val chatCount = remember(version) { app.db.chats("").size }
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier.fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.42f))
                        .clickable { menu = false }
                )
                Surface(
                    modifier = Modifier.align(Alignment.TopEnd)
                        .padding(top = 60.dp, end = 8.dp)
                        .widthIn(min = 230.dp, max = 290.dp),
                    color = Color(0xFF24242A),
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, Line),
                    shadowElevation = 12.dp,
                ) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        MenuCardItem(
                            icon = Icons.Default.AddComment,
                            tint = AccentGreen,
                            title = "New Chat",
                            subtitle = "Fresh conversation",
                            onClick = { menu = false; open("") },
                        )
                        MenuCardItem(
                            icon = Icons.Default.History,
                            tint = AccentBlue,
                            title = "Chat History",
                            subtitle = if (chatCount > 0) "$chatCount saved chats" else "Search & manage",
                            badge = if (otherRunningChat != null) "LIVE" else null,
                            badgeColor = AccentAmber,
                            onClick = { menu = false; go(Screen.HISTORY) },
                        )
                        MenuCardItem(
                            icon = Icons.Default.Extension,
                            tint = AccentAmber,
                            title = "Plugins",
                            subtitle = if (connectedMcp > 0) "$connectedMcp MCP connected" else "MCP & GitHub",
                            badge = if (connectedMcp > 0) "$connectedMcp" else null,
                            badgeColor = AccentGreen,
                            onClick = { menu = false; go(Screen.PLUGINS) },
                        )
                        HorizontalDivider(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), color = Line.copy(alpha = 0.7f))
                        MenuCardItem(
                            icon = Icons.Default.Settings,
                            tint = Color(0xFFD0D0DA),
                            title = "Settings",
                            subtitle = if (llm.model != null) "${llm.backend} • ${app.contextTokens / 1024}K ctx" else "Models & permissions",
                            badge = if (diagCount > 0) "$diagCount" else null,
                            badgeColor = AccentRed,
                            onClick = { menu = false; go(Screen.SETTINGS) },
                        )
                    }
                }
            }
        }
    }

    viewing?.let { Viewer(it) { viewing = null } }
}

@Composable
private fun MenuCardItem(
    icon: ImageVector,
    tint: Color,
    title: String,
    subtitle: String,
    badge: String? = null,
    badgeColor: Color = AccentGreen,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = {
            Row(
                Modifier.widthIn(min = 210.dp).padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    Modifier.size(34.dp).background(tint.copy(alpha = 0.14f), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Color(0xFFF0F0F3))
                    Text(subtitle, fontSize = 11.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (badge != null) {
                    Surface(color = badgeColor.copy(alpha = 0.18f), shape = RoundedCornerShape(999.dp)) {
                        Text(badge, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = badgeColor, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                    }
                }
            }
        },
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
    )
}

@Composable
private fun EmptyChatState(
    hasModel: Boolean,
    connectedMcp: Int,
    onPrompt: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPlugins: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier.padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(56.dp).background(SurfaceHigh, RoundedCornerShape(18.dp)).padding(1.dp),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Default.AutoAwesome, null, tint = if (hasModel) AccentGreen else Dim, modifier = Modifier.size(28.dp))
        }
        Spacer(Modifier.height(14.dp))
        Text(
            if (hasModel) "Kya help chahiye?" else "Model setup karo",
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            if (hasModel) "Offline local AI • Web search • Project ZIP • MCP & GitHub"
            else "Pehle Settings se model download ya .litertlm import karo",
            fontSize = 13.sp,
            color = Dim,
        )
        Spacer(Modifier.height(18.dp))
        if (!hasModel) {
            Button(onClick = onOpenSettings, shape = RoundedCornerShape(14.dp)) {
                Icon(Icons.Default.Download, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Models kholo")
            }
        } else {
            val suggestions = buildList {
                add(Triple("MCP check", "Check karo MCP se kya connected hai", Icons.Default.Hub))
                add(Triple("Web search", "Latest Android Kotlin updates search karo", Icons.Default.Public))
                add(Triple("GitHub repos", "Mere GitHub repos dikhao", Icons.Default.Code))
                add(Triple("Code help", "Ek clean Kotlin coroutine example do", Icons.Default.AutoAwesome))
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().widthIn(max = 360.dp)) {
                suggestions.chunked(2).forEach { pair ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pair.forEach { (label, prompt, icon) ->
                            Surface(
                                color = CardColor,
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, Line),
                                modifier = Modifier.weight(1f).clickable { onPrompt(prompt) },
                            ) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(icon, null, tint = Dim, modifier = Modifier.size(16.dp))
                                    Text(label, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
            if (connectedMcp == 0) {
                Spacer(Modifier.height(12.dp))
                TextButton(onClick = onOpenPlugins) {
                    Icon(Icons.Default.Extension, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("MCP ya GitHub connect karo", fontSize = 12.sp)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Composer(app: AgentApp, chatId: String, messages: List<Msg>, open: (String) -> Unit, go: (Screen) -> Unit, view: (Att) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val files = app.attachments(chatId)
    val draft = app.drafts[chatId].orEmpty()
    val web = app.webEnabled
    val thinking = app.thinkingEnabled
    val effort = app.effortLevel
    val mcpServers by app.mcp.servers.collectAsState()
    val mcpStates by app.mcp.states.collectAsState()
    val connectedMcp = remember(mcpServers, mcpStates) {
        mcpServers.count { it.enabled && mcpStates[it.id]?.phase == McpStatus.CONNECTED }
    }
    var plus by remember { mutableStateOf(false) }
    var error by remember(chatId) { mutableStateOf<String?>(null) }
    var denied by remember { mutableStateOf<String?>(null) }
    var toolList by remember { mutableStateOf(false) }
    var copying by remember { mutableIntStateOf(0) }
    var recording by remember { mutableStateOf(false) }
    var camera by rememberSaveable { mutableStateOf<String?>(null) }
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
                    .onSuccess { files.add(it); app.postNotice("Attached ${it.name}", NoticeKind.SUCCESS) }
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
        if (Build.VERSION.SDK_INT >= 33 && !granted(context, Manifest.permission.POST_NOTIFICATIONS)) {
            askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        error = null
        val text = draft.trim()
        val sending = files.toList()
        val id = chatId.ifEmpty { app.db.createChat(text.ifEmpty { sending.first().name }) }
        app.generator.send(id, text, sending)
        app.drafts.remove(chatId)
        files.clear()
        open(id)
    }

    val borderColor by animateColorAsState(
        when {
            recording -> AccentRed.copy(alpha = 0.65f)
            draft.isNotBlank() -> Color(0xFF52525C)
            else -> Line
        },
        label = "composerBorder",
    )

    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // Error line if any.
        AnimatedVisibility(visible = error != null) {
            error?.let {
                Row(
                    Modifier.padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(Icons.Default.Error, null, tint = AccentRed, modifier = Modifier.size(14.dp))
                    Text(it, color = AccentRed, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    IconButton(onClick = { error = null }, modifier = Modifier.size(20.dp)) {
                        Icon(Icons.Default.Close, "Dismiss", tint = Dim, modifier = Modifier.size(13.dp))
                    }
                }
            }
        }

        // Quick-toggle pill bar (always synced with Settings via AgentApp).
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            QuickChip(
                icon = Icons.Default.Public,
                label = "Web",
                active = web,
                activeColor = AccentBlue,
                onClick = { app.setBoolPref("web", !web) },
            )
            QuickChip(
                icon = Icons.Default.Psychology,
                label = "Think",
                active = thinking,
                activeColor = AccentAmber,
                onClick = { app.setBoolPref("thinking", !thinking) },
            )
            QuickChip(
                icon = Icons.Default.Speed,
                label = effort.label,
                active = true,
                activeColor = Color(0xFFD4D4DC),
                onClick = {
                    val next = Effort.entries[(effort.ordinal + 1) % Effort.entries.size]
                    app.setEffortPref(next)
                },
            )
            if (connectedMcp > 0 || mcpServers.isNotEmpty()) {
                QuickChip(
                    icon = Icons.Default.Hub,
                    label = if (connectedMcp > 0) "MCP $connectedMcp" else "MCP",
                    active = connectedMcp > 0,
                    activeColor = AccentGreen,
                    onClick = { toolList = true },
                )
            }
            if (files.any { it.kind == Kind.ZIP }) {
                QuickChip(
                    icon = Icons.Default.FolderZip,
                    label = "ZIP tools",
                    active = true,
                    activeColor = AccentBlue,
                    onClick = { toolList = true },
                )
            }
        }

        Surface(
            color = CardColor,
            shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.dp, borderColor),
            modifier = Modifier.fillMaxWidth().animateContentSize(spring(stiffness = Spring.StiffnessMediumLow)),
        ) {
            Column {
                if (files.isNotEmpty() || copying > 0) {
                    LazyRow(
                        Modifier.padding(start = 10.dp, end = 10.dp, top = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        items(files, key = { it.path }) { a ->
                            AttachmentCard(a, { view(a) }) {
                                files.remove(a)
                                File(a.path).delete()
                            }
                        }
                        if (copying > 0) item {
                            Surface(color = SurfaceHigh, shape = RoundedCornerShape(12.dp), modifier = Modifier.size(48.dp)) {
                                Box(contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = AccentBlue)
                                }
                            }
                        }
                    }
                }
                if (recording) {
                    RecordingBar(
                        recorder,
                        cancel = { recorder.cancel(); recording = false },
                        stop = {
                            runCatching { recorder.stop(context) }.onSuccess { files.add(it) }.onFailure { error = it.message }
                            recording = false
                        },
                    )
                } else {
                    Row(Modifier.padding(horizontal = 6.dp, vertical = 5.dp), verticalAlignment = Alignment.Bottom) {
                        IconButton(onClick = { plus = true }, modifier = Modifier.size(40.dp)) {
                            Box(Modifier.size(30.dp).background(SurfaceHigh, CircleShape), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Add, "Add", modifier = Modifier.size(20.dp))
                            }
                        }
                        BasicTextField(
                            value = draft,
                            onValueChange = { app.drafts[chatId] = it },
                            maxLines = 6,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
                            modifier = Modifier.weight(1f).padding(vertical = 10.dp, horizontal = 6.dp),
                            decorationBox = { field ->
                                Box {
                                    if (draft.isEmpty()) Text("Message Agent...", color = Dim, fontSize = 15.sp)
                                    field()
                                }
                            },
                        )
                        IconButton(
                            onClick = {
                                if (granted(context, Manifest.permission.RECORD_AUDIO)) record()
                                else askMic.launch(Manifest.permission.RECORD_AUDIO)
                            },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(Icons.Default.Mic, "Voice", tint = Dim, modifier = Modifier.size(20.dp))
                        }
                        val ready = (draft.isNotBlank() || files.isNotEmpty()) && running == null && copying == 0
                        if (running != null) {
                            FilledIconButton(
                                onClick = { app.generator.stop(running.id) },
                                modifier = Modifier.size(40.dp),
                                colors = IconButtonDefaults.filledIconButtonColors(containerColor = AccentRed, contentColor = Color(0xFF18181B)),
                            ) {
                                Icon(Icons.Default.Stop, "Stop", modifier = Modifier.size(20.dp))
                            }
                        } else {
                            FilledIconButton(
                                enabled = ready,
                                onClick = ::send,
                                modifier = Modifier.size(40.dp),
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = Color(0xFFECECF2),
                                    contentColor = Color(0xFF18181B),
                                    disabledContainerColor = SurfaceHigh,
                                    disabledContentColor = Dim,
                                ),
                            ) {
                                Icon(Icons.Default.ArrowUpward, "Send", modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    // Polished Add & Agent Tools bottom sheet menu card.
    if (plus) {
        ModalBottomSheet(
            onDismissRequest = { plus = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Color(0xFF1F1F24),
            dragHandle = {
                Box(Modifier.padding(top = 10.dp, bottom = 6.dp).width(36.dp).height(4.dp).background(Line, RoundedCornerShape(2.dp)))
            },
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Add to message", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                val attachTiles = listOf(
                    Triple("Camera", Icons.Default.PhotoCamera, AccentGreen) to {
                        plus = false
                        if (granted(context, Manifest.permission.CAMERA)) openCamera() else askCamera.launch(Manifest.permission.CAMERA)
                    },
                    Triple("Photos", Icons.Default.Image, AccentBlue) to {
                        plus = false
                        pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    Triple("Videos", Icons.Default.Videocam, AccentAmber) to {
                        plus = false
                        pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                    },
                    Triple("Files & documents", Icons.Default.Description, Color(0xFFD4D4DC)) to {
                        plus = false
                        pickFiles.launch(arrayOf("*/*"))
                    },
                    Triple("ZIP", Icons.Default.FolderZip, AccentBlue) to {
                        plus = false
                        pickFiles.launch(arrayOf("application/zip", "application/x-zip-compressed"))
                    },
                    Triple("Audio", Icons.Default.GraphicEq, AccentGreen) to {
                        plus = false
                        pickFiles.launch(arrayOf("audio/*"))
                    },
                )
                attachTiles.chunked(3).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { (meta, action) ->
                            val (label, icon, tint) = meta
                            Surface(
                                color = CardColor,
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.dp, Line),
                                modifier = Modifier.weight(1f).clickable(onClick = action),
                            ) {
                                Column(
                                    Modifier.padding(vertical = 14.dp, horizontal = 6.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Box(
                                        Modifier.size(38.dp).background(tint.copy(alpha = 0.14f), RoundedCornerShape(12.dp)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
                                    }
                                    Text(label, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = Line.copy(alpha = 0.65f))
                Text("Agent tools", fontSize = 13.sp, color = Dim, fontWeight = FontWeight.Medium)

                SheetToggleRow(Icons.Default.Public, AccentBlue, "Web search", "Live search & ChatGPT-style sources", web) {
                    app.setBoolPref("web", it)
                }
                SheetToggleRow(Icons.Default.Psychology, AccentAmber, "Thinking", "Deeper reasoning before reply", thinking) {
                    app.setBoolPref("thinking", it)
                }

                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Effort", fontSize = 14.sp, modifier = Modifier.weight(1f))
                    Effort.entries.forEach { e ->
                        FilterChip(
                            selected = effort == e,
                            onClick = { app.setEffortPref(e) },
                            label = { Text(e.label, fontSize = 12.sp) },
                        )
                    }
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = { plus = false; go(Screen.SETTINGS) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.Default.Tune, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Provider & model", fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = { plus = false; toolList = true },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.Default.Build, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Available tools", fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }

    denied?.let { why ->
        AlertDialog(
            { denied = null },
            confirmButton = { TextButton({ denied = null; openAppSettings(context) }) { Text("Settings kholo") } },
            dismissButton = { TextButton({ denied = null }) { Text("Band karo") } },
            text = { Text(why) },
        )
    }

    if (toolList) {
        val states by app.mcp.states.collectAsState()
        val servers by app.mcp.servers.collectAsState()
        AlertDialog(
            onDismissRequest = { toolList = false },
            confirmButton = { TextButton({ toolList = false }) { Text("OK") } },
            title = { Text("Available tools") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ToolGroupRow("Built-in (Offline)", "read_file, zip_list, zip_search, zip_read", AccentGreen)
                    ToolGroupRow(
                        "Web Search",
                        if (web) "web_search, fetch_page, check_download, image_search" else "OFF (toggle in composer)",
                        if (web) AccentBlue else Dim,
                    )
                    val ghOn = app.secrets.get("github") != null && app.githubToolsEnabled
                    ToolGroupRow(
                        "GitHub Plugin",
                        if (ghOn) "12 tools: repos, code, branches, PR/issues, Actions, write w/ approval" else "Not connected / OFF",
                        if (ghOn) AccentGreen else Dim,
                    )
                    if (servers.isEmpty()) {
                        ToolGroupRow("MCP Servers", "None added yet (Plugins → MCP)", Dim)
                    } else {
                        servers.forEach { s ->
                            val st = states[s.id]
                            val active = s.enabled && st?.phase == McpStatus.CONNECTED
                            val tCount = st?.tools?.count { it.getString("name") !in s.disabledTools } ?: 0
                            ToolGroupRow(
                                "MCP • ${s.name}",
                                when {
                                    !s.enabled -> "Disabled"
                                    active -> "$tCount tools, ${st?.resources?.size ?: 0} res, ${st?.prompts?.size ?: 0} prompts"
                                    else -> st?.status ?: "Disconnected"
                                },
                                when {
                                    active -> AccentGreen
                                    st?.phase == McpStatus.AUTH_REQUIRED -> AccentAmber
                                    st?.phase == McpStatus.ERROR -> AccentRed
                                    else -> Dim
                                },
                            )
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun QuickChip(icon: ImageVector, label: String, active: Boolean, activeColor: Color, onClick: () -> Unit) {
    val bg by animateColorAsState(if (active) activeColor.copy(alpha = 0.14f) else SurfaceSoft, label = "chipBg")
    val brd by animateColorAsState(if (active) activeColor.copy(alpha = 0.42f) else Line, label = "chipBorder")
    val fg by animateColorAsState(if (active) activeColor else Dim, label = "chipFg")
    Surface(color = bg, shape = RoundedCornerShape(999.dp), border = BorderStroke(1.dp, brd), modifier = Modifier.clickable(onClick = onClick)) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(icon, null, tint = fg, modifier = Modifier.size(13.dp))
            Text(label, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = fg, maxLines = 1)
        }
    }
}

@Composable
private fun SheetToggleRow(icon: ImageVector, tint: Color, title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Surface(
        color = CardColor,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, if (checked) tint.copy(alpha = 0.4f) else Line),
        modifier = Modifier.fillMaxWidth().clickable { onChange(!checked) },
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(34.dp).background(tint.copy(alpha = 0.14f), RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(subtitle, fontSize = 11.sp, color = Dim)
            }
            Switch(checked, onChange)
        }
    }
}

@Composable
private fun ToolGroupRow(title: String, detail: String, color: Color) {
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PulseDot(color, active = false, size = 7.dp, modifier = Modifier.padding(top = 4.dp))
        Column {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(detail, fontSize = 11.sp, color = Dim)
        }
    }
}

@Composable
private fun RecordingBar(recorder: Recorder, cancel: () -> Unit, stop: () -> Unit) {
    val level by recorder.level.collectAsState()
    val elapsed by recorder.elapsed.collectAsState()
    val levels = remember { mutableStateListOf<Float>() }
    LaunchedEffect(elapsed) {
        levels.add(level)
        if (levels.size > 32) levels.removeAt(0)
        if (elapsed >= 30_000) stop()
    }
    Row(Modifier.padding(6.dp).height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(cancel) { Icon(Icons.Default.Close, "Cancel recording") }
        PulseDot(AccentRed, active = true, size = 8.dp)
        Spacer(Modifier.width(4.dp))
        Text(timeText(elapsed), color = AccentRed, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        Row(
            Modifier.weight(1f).padding(horizontal = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            levels.forEach {
                Box(Modifier.width(3.dp).height((4 + it * 32).dp).background(Color(0xFFE0E0E6), RoundedCornerShape(2.dp)))
            }
        }
        FilledIconButton(
            stop,
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = AccentRed, contentColor = Color(0xFF18181B)),
        ) { Icon(Icons.Default.Stop, "Stop recording") }
    }
}

private fun objects(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { a.getJSONObject(it) }

@Composable
private fun MessageItem(app: AgentApp, m: Msg, llm: LlmState, animate: Boolean, view: (Att) -> Unit) {
    val context = LocalContext.current
    if (m.role == "user") {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (m.attachments.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(m.attachments, key = { it.path }) { a -> AttachmentCard(a, { view(a) }) }
            }
            if (m.text.isNotEmpty()) {
                Surface(
                    color = SurfaceHigh,
                    shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 6.dp),
                    border = BorderStroke(1.dp, Line),
                    modifier = Modifier.widthIn(max = 320.dp),
                ) {
                    Box(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) { Markdown(m.text) }
                }
            }
        }
        return
    }
    val meta = remember(m.meta) { runCatching { JSONObject(m.meta ?: "{}") }.getOrDefault(JSONObject()) }
    val tools = objects(meta.optJSONArray("tools"))
    val sources = objects(meta.optJSONArray("sources"))
    val groups = objects(meta.optJSONArray("images"))
    val blocks = remember(m.text) { Md.parse(m.text) }
    val streaming = m.status == Status.STREAMING
    val phase = meta.optString("phase").ifBlank { null }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (tools.isNotEmpty()) ToolActivityCard(tools, streaming, animate)

        // ChatGPT-style compact sources strip while searching or when done.
        if (sources.isNotEmpty()) {
            SourcesChipBar(sources, animate)
        }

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

        val note = when (m.status) {
            Status.QUEUED -> "Queue mein hai…"
            Status.STREAMING -> when {
                llm.loading -> "Model load ho raha hai…"
                meta.optBoolean("thinking") -> "Soch raha hai…"
                tools.any { it.optString("state") == "running" } -> null
                phase != null && m.text.isEmpty() -> phase
                m.text.isEmpty() -> "Soch raha hai…"
                else -> null
            }
            Status.FAILED -> "Fail: ${m.error}"
            Status.CANCELLED -> "Roka gaya"
            Status.INTERRUPTED -> "Adhoora reh gaya (app band ho gayi thi)"
            Status.DONE -> null
        }

        AnimatedVisibility(
            visible = note != null || (streaming && m.text.isEmpty() && tools.none { it.optString("state") == "running" }),
            enter = fadeIn(tween(180)) + slideInVertically { it / 3 },
            exit = fadeOut(tween(150)),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (m.status == Status.STREAMING || m.status == Status.QUEUED) {
                    ThinkingWave(if (meta.optBoolean("thinking")) AccentAmber else AccentBlue)
                } else if (m.status == Status.FAILED) {
                    Icon(Icons.Default.Error, null, tint = AccentRed, modifier = Modifier.size(15.dp))
                }
                note?.let {
                    Text(
                        it,
                        fontSize = 12.sp,
                        color = if (m.status == Status.FAILED) AccentRed else Dim,
                    )
                }
            }
        }

        // Actions & telemetry footer on completed replies.
        if (m.status == Status.DONE && m.text.isNotBlank()) {
            val t = meta.optJSONObject("tokens")
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                IconButton(
                    onClick = {
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("AGENT", m.text))
                        app.postNotice("Answer copied", NoticeKind.SUCCESS)
                    },
                    modifier = Modifier.size(32.dp),
                ) { Icon(Icons.Default.ContentCopy, "Copy", tint = Dim, modifier = Modifier.size(15.dp)) }
                IconButton(onClick = { share(context, m.text) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Share, "Share", tint = Dim, modifier = Modifier.size(15.dp))
                }
                IconButton(onClick = { app.generator.retry(m.id) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Refresh, "Retry", tint = Dim, modifier = Modifier.size(15.dp))
                }
                Spacer(Modifier.weight(1f))
                val info = listOfNotNull(
                    m.backend,
                    t?.takeIf { app.showTokens }?.let {
                        "${it.optInt("output")} tok • %.1f t/s".format(it.optDouble("tps"))
                    },
                ).joinToString(" • ")
                if (info.isNotBlank()) {
                    Surface(color = SurfaceSoft, shape = RoundedCornerShape(999.dp)) {
                        Text(info, fontSize = 10.sp, color = Dim, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                    }
                }
            }
        }

        if (m.status == Status.FAILED || m.status == Status.CANCELLED || m.status == Status.INTERRUPTED) {
            OutlinedButton(onClick = { app.generator.retry(m.id) }, shape = RoundedCornerShape(12.dp)) {
                Icon(Icons.Default.Refresh, null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(5.dp))
                Text("Retry")
            }
        }
    }
}

@Composable
private fun Carousel(group: JSONObject) {
    val items = objects(group.optJSONArray("items"))
    var viewing by remember { mutableStateOf<JSONObject?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(group.optString("query"), fontSize = 12.sp, color = Dim, fontWeight = FontWeight.Medium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(items) { _, item ->
                Surface(
                    color = CardColor,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, Line),
                    modifier = Modifier.width(if (items.size == 1) 280.dp else 170.dp).clickable { viewing = item },
                ) {
                    Column {
                        Picture(item.optString("url"), Modifier.fillMaxWidth().height(if (items.size == 1) 180.dp else 115.dp).clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)))
                        Text(item.optString("title"), fontSize = 11.sp, color = Dim, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(8.dp))
                    }
                }
            }
        }
    }
    viewing?.let { WebImageViewer(it.optString("url"), it.optString("title"), it.optString("page")) { viewing = null } }
}

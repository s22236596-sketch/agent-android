package com.agent.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

val Background = Color(0xFF18181B)
val CardColor = Color(0xFF242428)
val Line = Color(0xFF34343A)
val Dim = Color(0xFF9A9AA2)
private val Colors = darkColorScheme(
    background = Background,
    surface = Background,
    surfaceContainer = CardColor,
    primary = Color(0xFFE6E6EC),
    onPrimary = Color(0xFF18181B),
    onBackground = Color(0xFFF0F0F3),
    onSurface = Color(0xFFF0F0F3),
    outline = Line,
)

enum class Screen { CHAT, MENU, HISTORY, SETTINGS, PLUGINS }

/** Appearance values that Settings can change while the app is open. */
object Appearance {
    var scale by mutableFloatStateOf(1f)
    var spacing by mutableFloatStateOf(1.35f)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as AgentApp
        app.syncPrefs()
        handleIntent(intent, app)
        setContent {
            val density = LocalDensity.current
            MaterialTheme(colorScheme = Colors) {
                CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale * Appearance.scale)) {
                    Surface(Modifier.fillMaxSize()) {
                        ProvideTextStyle(TextStyle(fontSize = 15.sp, lineHeight = Appearance.spacing.em)) {
                            Box(Modifier.safeDrawingPadding()) { Root(app) }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent, application as AgentApp)
    }

    private fun handleIntent(intent: Intent?, app: AgentApp) {
        if (intent == null) return
        val data = intent.data
        if (data != null && data.scheme == "agent" && data.host == "oauth") {
            app.oauthCallback.value = data
            intent.data = null
        }
        intent.getStringExtra("openChatId")?.let { chatId ->
            app.pendingOpenChat.value = chatId
            intent.removeExtra("openChatId")
        }
    }
}

@Composable
private fun Root(app: AgentApp) {
    val scope = rememberCoroutineScope()
    var screen by rememberSaveable { mutableStateOf(Screen.CHAT) }
    var chatId by rememberSaveable { mutableStateOf(app.generator.prefs.getString("lastChat", "").orEmpty()) }
    val notice by app.notice.collectAsState()
    val oauthUri by app.oauthCallback.collectAsState()
    val openChatReq by app.pendingOpenChat.collectAsState()
    val approval by app.approvals.pending.collectAsState()

    fun open(id: String) {
        chatId = id
        app.generator.prefs.edit().putString("lastChat", id).apply()
        screen = Screen.CHAT
    }

    LaunchedEffect(openChatReq) {
        openChatReq?.let { id ->
            open(id)
            app.pendingOpenChat.value = null
        }
    }

    LaunchedEffect(oauthUri) {
        val uri = oauthUri ?: return@LaunchedEffect
        app.oauthCallback.value = null
        screen = Screen.PLUGINS
        scope.launch(Dispatchers.IO) {
            app.mcp.finishOAuth(uri)
                .onSuccess { srv -> app.postNotice("${srv.name} OAuth connected!", NoticeKind.SUCCESS) }
                .onFailure { err -> app.postNotice(err.message ?: "OAuth fail", NoticeKind.ERROR) }
        }
    }

    val back = { screen = Screen.CHAT }
    BackHandler(screen != Screen.CHAT, back)

    if (app.animationsEnabled) {
        AnimatedContent(
            targetState = screen,
            transitionSpec = {
                if (targetState == Screen.CHAT) {
                    (slideInHorizontally(tween(220)) { -it / 5 } + fadeIn(tween(180))) togetherWith
                        (slideOutHorizontally(tween(200)) { it / 4 } + fadeOut(tween(150)))
                } else {
                    (slideInHorizontally(tween(220)) { it / 4 } + fadeIn(tween(180))) togetherWith
                        (slideOutHorizontally(tween(200)) { -it / 5 } + fadeOut(tween(150)))
                }
            },
            label = "screenTransition",
        ) { current ->
            when (current) {
                Screen.CHAT -> ChatScreen(app, chatId, ::open) { screen = it }
                Screen.MENU -> AgentMenuScreen(app, ::open, { screen = it }, back)
                Screen.HISTORY -> History(app, chatId, ::open, back)
                Screen.SETTINGS -> SettingsScreen(app, chatId, ::open, back)
                Screen.PLUGINS -> PluginsScreen(app, chatId, ::open, back)
            }
        }
    } else {
        when (screen) {
            Screen.CHAT -> ChatScreen(app, chatId, ::open) { screen = it }
            Screen.MENU -> AgentMenuScreen(app, ::open, { screen = it }, back)
            Screen.HISTORY -> History(app, chatId, ::open, back)
            Screen.SETTINGS -> SettingsScreen(app, chatId, ::open, back)
            Screen.PLUGINS -> PluginsScreen(app, chatId, ::open, back)
        }
    }

    NoticeHost(app, notice)

    approval?.let { request ->
        ApprovalDialogCard(request) { allow -> app.approvals.resolve(allow) }
    }
}

@Composable
fun TopBar(
    title: String,
    onBack: (() -> Unit)? = null,
    subtitle: (@Composable () -> Unit)? = null,
    action: @Composable () -> Unit = {},
) {
    Surface(color = Background) {
        Column {
            Row(
                Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onBack != null) {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                } else {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        Modifier
                            .size(10.dp)
                            .background(AccentGreen, RoundedCornerShape(3.dp))
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Column(Modifier.weight(1f).padding(start = 6.dp)) {
                    Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.2.sp)
                    subtitle?.invoke()
                }
                action()
            }
            HorizontalDivider(color = Line.copy(alpha = 0.55f))
        }
    }
}

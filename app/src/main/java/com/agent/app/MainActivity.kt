package com.agent.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

val Background = Color(0xFF1E1E20)
val CardColor = Color(0xFF2A2A2D)
val Line = Color(0xFF3A3A3D)
val Dim = Color(0xFF9A9A9F)
private val Colors = darkColorScheme(
    background = Background, surface = Background, surfaceContainer = CardColor,
    primary = Color(0xFFD9D9DE), onPrimary = Color(0xFF1E1E20),
    onBackground = Color(0xFFECECEF), onSurface = Color(0xFFECECEF), outline = Line,
)

enum class Screen { CHAT, HISTORY, SETTINGS, PLUGINS }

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
        Appearance.scale = app.generator.prefs.getFloat("fontScale", 1f)
        Appearance.spacing = app.generator.prefs.getFloat("lineSpacing", 1.35f)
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
}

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
    val back = { screen = Screen.CHAT }
    BackHandler(screen != Screen.CHAT, back)
    when (screen) {
        Screen.CHAT -> ChatScreen(app, chatId, ::open) { screen = it }
        Screen.HISTORY -> History(app, chatId, ::open, back)
        Screen.SETTINGS -> SettingsScreen(app, chatId, ::open, back)
        Screen.PLUGINS -> PluginsScreen(app, back)
    }
    val approval by app.approvals.pending.collectAsState()
    approval?.let { request ->
        AlertDialog(
            onDismissRequest = { request.answer.complete(false) },
            title = { Text(request.title) },
            text = { Text(request.detail) },
            confirmButton = { TextButton({ request.answer.complete(true) }) { Text("Allow") } },
            dismissButton = { TextButton({ request.answer.complete(false) }) { Text("Mana karo") } },
        )
    }
}

@Composable
fun TopBar(title: String, onBack: (() -> Unit)? = null, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        Text(title, fontSize = 18.sp, modifier = Modifier.weight(1f).padding(start = 8.dp))
        action()
    }
}

package com.agent.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URI
import kotlin.math.abs

// Refined graphite dark palette + subtle semantic accents.
val SurfaceHigh = Color(0xFF2D2D32)
val SurfaceSoft = Color(0xFF232327)
val AccentGreen = Color(0xFF4ADE80)
val AccentBlue = Color(0xFF60A5FA)
val AccentAmber = Color(0xFFFBBF24)
val AccentRed = Color(0xFFF87171)

/** Pure JVM helpers for ChatGPT-style short source names and host extraction (unit testable). */
object SourceMeta {
    private val KNOWN = mapOf(
        "wikipedia.org" to "Wiki",
        "en.wikipedia.org" to "Wiki",
        "wikimedia.org" to "Wikimedia",
        "github.com" to "GitHub",
        "gist.github.com" to "GitHub",
        "stackoverflow.com" to "Stack",
        "stackexchange.com" to "Stack",
        "reddit.com" to "Reddit",
        "medium.com" to "Medium",
        "youtube.com" to "YouTube",
        "youtu.be" to "YouTube",
        "x.com" to "X",
        "twitter.com" to "X",
        "news.ycombinator.com" to "HN",
        "arxiv.org" to "arXiv",
        "huggingface.co" to "HF",
        "developer.android.com" to "Android",
        "kotlinlang.org" to "Kotlin",
        "docs.github.com" to "Docs",
        "modelcontextprotocol.io" to "MCP",
        "openai.com" to "OpenAI",
        "anthropic.com" to "Anthropic",
        "google.com" to "Google",
        "bbc.com" to "BBC",
        "bbc.co.uk" to "BBC",
        "reuters.com" to "Reuters",
        "theverge.com" to "Verge",
        "techcrunch.com" to "TC",
        "npmjs.com" to "npm",
        "pypi.org" to "PyPI",
        "dev.to" to "DEV",
        "geeksforgeeks.org" to "GFG",
        "w3schools.com" to "W3S",
        "mozilla.org" to "MDN",
        "developer.mozilla.org" to "MDN",
        "duckduckgo.com" to "DDG",
    )

    private val BADGE_COLORS = listOf(
        0xFF3B82F6L,
        0xFF10B981L,
        0xFFF59E0BL,
        0xFFEF4444L,
        0xFF06B6D4L,
        0xFFEC4899L,
        0xFF84CC16L,
        0xFFF97316L,
    )

    fun host(url: String): String = runCatching {
        URI(url).host.orEmpty().lowercase().removePrefix("www.").removePrefix("m.")
    }.getOrDefault(
        url.substringAfter("://", url).substringBefore('/').substringBefore('?').lowercase().removePrefix("www.")
    )

    /** Returns a crisp 1-word label like "GitHub", "Wiki", "Reddit" — never a full URL. */
    fun shortName(url: String): String {
        val h = host(url)
        if (h.isBlank()) return "Web"
        KNOWN[h]?.let { return it }
        KNOWN.entries.firstOrNull { h.endsWith(".${it.key}") }?.let { return it.value }
        val parts = h.split('.').filter { it.isNotBlank() && it !in setOf("www", "m", "en", "docs", "blog", "api", "app", "co", "com", "org", "net", "io", "in", "uk") }
        val core = parts.firstOrNull() ?: h.substringBefore('.')
        val word = core.replace(Regex("[^A-Za-z0-9]"), "").ifBlank { "Web" }.take(11)
        return word.replaceFirstChar { it.uppercaseChar() }
    }

    fun badgeColorHex(host: String): Long = BADGE_COLORS[abs(host.hashCode()) % BADGE_COLORS.size]
}

private fun sourceBadgeColor(host: String): Color = Color(SourceMeta.badgeColorHex(host))

private val faviconCache = object : LruCache<String, Bitmap>(64) {}

private fun fetchFavicon(host: String): Bitmap? {
    if (host.isBlank()) return null
    faviconCache.get(host)?.let { return it }
    val candidates = listOf(
        "https://www.google.com/s2/favicons?domain=$host&sz=64",
        "https://$host/favicon.ico",
    )
    for (u in candidates) {
        val bmp = runCatching {
            val r = Net.request(u, maxBytes = 128_000, timeoutMs = 4000, publicOnly = true)
            if (r.code in 200..299 && r.body.isNotEmpty()) {
                BitmapFactory.decodeByteArray(r.body, 0, r.body.size)
            } else null
        }.getOrNull()
        if (bmp != null) {
            faviconCache.put(host, bmp)
            return bmp
        }
    }
    return null
}

/** Circular website icon with instant monogram fallback and cached favicon fetch. */
@Composable
fun SourceFavicon(url: String, size: Dp = 18.dp, modifier: Modifier = Modifier) {
    val host = remember(url) { SourceMeta.host(url) }
    val label = remember(url) { SourceMeta.shortName(url) }
    val color = remember(host) { sourceBadgeColor(host) }
    val bitmap by produceState<Bitmap?>(faviconCache.get(host), host) {
        if (value == null) value = withContext(Dispatchers.IO) { fetchFavicon(host) }
    }
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(if (bitmap != null) Color.White else color.copy(alpha = 0.22f))
            .border(0.75.dp, Color.White.copy(alpha = 0.14f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(bitmap!!.asImageBitmap(), contentDescription = label, modifier = Modifier.fillMaxSize().padding(1.5.dp).clip(CircleShape))
        } else {
            Text(
                label.take(1).uppercase(),
                fontSize = (size.value * 0.52f).sp,
                fontWeight = FontWeight.Bold,
                color = color,
                maxLines = 1,
            )
        }
    }
}

/** Smooth breathing status indicator dot. */
@Composable
fun PulseDot(color: Color, active: Boolean = true, size: Dp = 8.dp, modifier: Modifier = Modifier) {
    val scale = if (active) {
        val transition = rememberInfiniteTransition(label = "pulse")
        val s by transition.animateFloat(
            initialValue = 0.78f,
            targetValue = 1.25f,
            animationSpec = infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "pulseScale",
        )
        s
    } else 1f
    val haloAlpha = if (active) 0.28f else 0f
    Box(modifier.size(size + 6.dp), contentAlignment = Alignment.Center) {
        if (active) {
            Box(Modifier.size(size + 6.dp).scale(scale).background(color.copy(alpha = haloAlpha), CircleShape))
        }
        Box(Modifier.size(size).background(color, CircleShape))
    }
}

/** Animated 3-dot wave used for thinking / loading / searching states. */
@Composable
fun ThinkingWave(color: Color = AccentAmber, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "wave")
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { i ->
            val phase by transition.animateFloat(
                initialValue = 0.3f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(550, delayMillis = i * 160, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "dot$i",
            )
            Box(
                Modifier
                    .size(5.dp)
                    .scale(0.8f + phase * 0.35f)
                    .alpha(phase)
                    .background(color, CircleShape)
            )
        }
    }
}

/** Compact rounded pill badge with optional pulsing indicator dot. */
@Composable
fun StatusPill(label: String, color: Color, pulsing: Boolean = false, onClick: (() -> Unit)? = null) {
    Surface(
        color = color.copy(alpha = 0.14f),
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, color.copy(alpha = 0.35f)),
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
    ) {
        Row(
            Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            PulseDot(color, active = pulsing, size = 6.dp)
            Text(label, fontSize = 11.sp, color = color, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * ChatGPT-style compact Sources strip:
 * - Each chip shows [favicon] + 1-word short name (e.g. "GitHub", "Wiki", "Reddit")
 * - Shows up to 3 chips directly
 * - If > 3 sources, adds a compact "+N more" pill with overlapping favicons
 * - Tapping "+N more" opens an animated bottom sheet with full details & links.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourcesChipBar(sources: List<JSONObject>, animate: Boolean = true) {
    if (sources.isEmpty()) return
    val links = LocalUriHandler.current
    var showSheet by remember { mutableStateOf(false) }

    val unique = remember(sources) {
        val seen = LinkedHashSet<String>()
        sources.filter { s ->
            val h = SourceMeta.host(s.optString("url"))
            val key = h.ifBlank { s.optString("url") }
            if (seen.add(key)) true else false
        }
    }
    val visible = unique.take(3)
    val overflow = unique.drop(3)

    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .then(if (animate) Modifier.animateContentSize() else Modifier),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        visible.forEach { s ->
            val url = s.optString("url")
            val shortName = remember(url) { SourceMeta.shortName(url) }
            Surface(
                color = SurfaceHigh,
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(1.dp, Line),
                modifier = Modifier.clickable { runCatching { links.openUri(url) } },
            ) {
                Row(
                    Modifier.padding(start = 5.dp, end = 10.dp, top = 5.dp, bottom = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SourceFavicon(url, size = 18.dp)
                    Text(shortName, fontSize = 12.sp, color = Color(0xFFEAEAEF), fontWeight = FontWeight.Medium, maxLines = 1)
                }
            }
        }
        if (overflow.isNotEmpty() || sources.size > visible.size) {
            val extraCount = (sources.size - visible.size).coerceAtLeast(overflow.size)
            Surface(
                color = SurfaceSoft,
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(1.dp, Line),
                modifier = Modifier.clickable { showSheet = true },
            ) {
                Row(
                    Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    val stacked = overflow.ifEmpty { sources.drop(visible.size) }.take(3)
                    Box(Modifier.width((16 + (stacked.size - 1).coerceAtLeast(0) * 10).dp).height(18.dp)) {
                        stacked.forEachIndexed { idx, s ->
                            SourceFavicon(
                                s.optString("url"),
                                size = 16.dp,
                                modifier = Modifier.align(Alignment.CenterStart).offset(x = (idx * 10).dp),
                            )
                        }
                    }
                    Text("+$extraCount more", fontSize = 12.sp, color = Dim, fontWeight = FontWeight.Medium, maxLines = 1)
                }
            }
        }
    }

    if (showSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Color(0xFF1F1F23),
            dragHandle = {
                Box(
                    Modifier
                        .padding(top = 10.dp, bottom = 6.dp)
                        .width(36.dp)
                        .height(4.dp)
                        .background(Line, RoundedCornerShape(2.dp))
                )
            },
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 12.dp)) {
                    Icon(Icons.Default.Public, null, tint = AccentBlue, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Sources (${sources.size})", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    IconButton(onClick = { showSheet = false }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Close, "Close", tint = Dim, modifier = Modifier.size(18.dp))
                    }
                }
                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(sources) { idx, s ->
                        val url = s.optString("url")
                        val short = SourceMeta.shortName(url)
                        val host = SourceMeta.host(url)
                        val title = s.optString("title").ifBlank { short }
                        val snippet = s.optString("snippet")
                        Surface(
                            color = CardColor,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, Line),
                            modifier = Modifier.fillMaxWidth().clickable { runCatching { links.openUri(url) } },
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    SourceFavicon(url, size = 20.dp)
                                    Text(short, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = AccentBlue)
                                    Text("• $host", fontSize = 11.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    Text("[${idx + 1}]", fontSize = 11.sp, color = Dim, fontFamily = FontFamily.Monospace)
                                    Icon(Icons.AutoMirrored.Filled.OpenInNew, null, tint = Dim, modifier = Modifier.size(14.dp))
                                }
                                Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (snippet.isNotBlank()) {
                                    Text(snippet, fontSize = 12.sp, color = Dim, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun toolIcon(name: String): ImageVector = when {
    name.startsWith("web_") || name == "fetch_page" -> Icons.Default.Language
    name == "image_search" -> Icons.Default.Image
    name == "check_download" -> Icons.Default.Download
    name.startsWith("zip_") -> Icons.Default.FolderZip
    name.startsWith("github_") -> Icons.Default.Code
    name.startsWith("mcp_") -> Icons.Default.Hub
    name == "read_file" -> Icons.Default.Description
    else -> Icons.Default.Build
}

private fun toolDisplayLabel(name: String): String = when (name) {
    "web_search" -> "Searching web"
    "fetch_page" -> "Reading page"
    "image_search" -> "Finding images"
    "check_download" -> "Checking link"
    "read_file" -> "Reading file"
    "zip_list" -> "Scanning ZIP"
    "zip_search" -> "Searching ZIP"
    "zip_read" -> "Reading ZIP file"
    "mcp_status" -> "Checking MCP"
    "mcp_read_resource" -> "Reading MCP resource"
    else -> name.removePrefix("github_").replace('_', ' ').replaceFirstChar { it.uppercaseChar() }
}

private fun compactArgs(raw: String): String {
    val clean = raw.trim()
    if (!clean.startsWith("{")) return clean.take(60)
    return runCatching {
        val o = JSONObject(clean)
        val preferred = listOf("query", "subject", "path", "repo", "url", "filter", "name", "uri")
        for (k in preferred) {
            if (o.has(k) && o.optString(k).isNotBlank()) return@runCatching o.optString(k).take(60)
        }
        val firstKey = o.keys().asSequence().firstOrNull() ?: return@runCatching ""
        o.optString(firstKey).take(60)
    }.getOrDefault(clean.take(60))
}

/** Polished animated tool execution card with spring transitions and icons. */
@Composable
fun ToolActivityCard(tools: List<JSONObject>, streaming: Boolean, animate: Boolean = true) {
    var expanded by remember { mutableStateOf(false) }
    val runningTool = tools.lastOrNull { it.optString("state") == "running" }
    val allDone = runningTool == null && tools.all { it.optString("state") == "done" }
    val hasFailure = tools.any { it.optString("state") == "failed" }
    val borderColor = when {
        runningTool != null -> AccentBlue.copy(alpha = 0.45f)
        hasFailure -> AccentRed.copy(alpha = 0.4f)
        else -> Line
    }

    Surface(
        color = SurfaceSoft,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .then(if (animate) Modifier.animateContentSize(spring(stiffness = Spring.StiffnessMediumLow)) else Modifier)
            .clickable { expanded = !expanded },
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val lead = runningTool ?: tools.last()
                val leadState = lead.optString("state")
                when (leadState) {
                    "running" -> CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = AccentBlue)
                    "done" -> Icon(Icons.Default.CheckCircle, null, tint = AccentGreen, modifier = Modifier.size(15.dp))
                    else -> Icon(Icons.Default.Error, null, tint = AccentRed, modifier = Modifier.size(15.dp))
                }
                Icon(toolIcon(lead.optString("name")), null, tint = if (runningTool != null) AccentBlue else Dim, modifier = Modifier.size(15.dp))
                val headline = when {
                    runningTool != null -> "${toolDisplayLabel(lead.optString("name"))}…"
                    tools.size == 1 -> toolDisplayLabel(lead.optString("name"))
                    else -> "${tools.size} actions completed" + if (hasFailure) " (with error)" else ""
                }
                Text(
                    headline,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (runningTool != null) Color(0xFFEAEAEF) else Dim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                val argPreview = compactArgs(lead.optString("args"))
                if (!expanded && argPreview.isNotBlank() && (runningTool != null || tools.size == 1)) {
                    Text(argPreview, fontSize = 11.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 120.dp))
                }
                if (allDone && !expanded) {
                    val totalMs = tools.sumOf { it.optLong("ms", 0L) }
                    if (totalMs > 0) Text("${totalMs}ms", fontSize = 10.sp, color = Dim)
                }
                Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, tint = Dim, modifier = Modifier.size(16.dp))
            }

            if (expanded || (streaming && tools.size > 1 && runningTool != null)) {
                HorizontalDivider(color = Line.copy(alpha = 0.6f))
                tools.forEach { t ->
                    val name = t.optString("name")
                    val st = t.optString("state")
                    val ms = t.optLong("ms", 0L)
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            when (st) {
                                "running" -> CircularProgressIndicator(Modifier.size(11.dp), strokeWidth = 1.6.dp, color = AccentBlue)
                                "done" -> Icon(Icons.Default.CheckCircle, null, tint = AccentGreen, modifier = Modifier.size(12.dp))
                                else -> Icon(Icons.Default.Error, null, tint = AccentRed, modifier = Modifier.size(12.dp))
                            }
                            Text(name, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = Color(0xFFDADAE0), modifier = Modifier.weight(1f))
                            if (ms > 0) Text("${ms} ms", fontSize = 10.sp, color = Dim)
                        }
                        val arg = t.optString("args")
                        if (arg.isNotBlank()) Text(arg, fontSize = 10.sp, color = Dim, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (expanded) {
                            val detail = t.optString("detail")
                            if (detail.isNotBlank()) {
                                Surface(color = Color(0xFF17171A), shape = RoundedCornerShape(8.dp)) {
                                    SelectionContainer {
                                        Text(
                                            detail.take(450),
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = if (st == "failed") AccentRed else Color(0xFFB4B4BC),
                                            modifier = Modifier.fillMaxWidth().padding(8.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Global animated floating notice toast banner (auto-dismisses). */
@Composable
fun NoticeHost(app: AgentApp, notice: AppNotice?) {
    LaunchedEffect(notice?.id) {
        if (notice != null) {
            delay(3200)
            if (app.notice.value?.id == notice.id) app.clearNotice()
        }
    }
    Box(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 12.dp), contentAlignment = Alignment.TopCenter) {
        AnimatedVisibility(
            visible = notice != null,
            enter = slideInVertically { -it } + fadeIn(tween(220)),
            exit = slideOutVertically { -it } + fadeOut(tween(180)),
        ) {
            notice?.let { n ->
                val (color, icon) = when (n.kind) {
                    NoticeKind.SUCCESS -> AccentGreen to Icons.Default.CheckCircle
                    NoticeKind.WARNING -> AccentAmber to Icons.Default.Warning
                    NoticeKind.ERROR -> AccentRed to Icons.Default.Error
                    NoticeKind.INFO -> AccentBlue to Icons.Default.Info
                }
                Surface(
                    color = Color(0xFF28282E),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, color.copy(alpha = 0.5f)),
                    shadowElevation = 8.dp,
                    modifier = Modifier.fillMaxWidth().clickable { app.clearNotice() },
                ) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(icon, null, tint = color, modifier = Modifier.size(18.dp))
                        Text(n.text, fontSize = 13.sp, color = Color(0xFFF0F0F3), modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Icon(Icons.Default.Close, "Dismiss", tint = Dim, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

/** Rich animated permission / approval dialog for MCP & GitHub write actions. */
@Composable
fun ApprovalDialogCard(approval: Approval, onAnswer: (Boolean) -> Unit) {
    Dialog(onDismissRequest = { onAnswer(false) }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            color = Color(0xFF232328),
            shape = RoundedCornerShape(22.dp),
            border = BorderStroke(1.dp, AccentAmber.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        Modifier.size(40.dp).background(AccentAmber.copy(alpha = 0.16f), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.Shield, null, tint = AccentAmber, modifier = Modifier.size(22.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(approval.title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text("${approval.category} • ${approval.source}", fontSize = 12.sp, color = AccentAmber)
                    }
                }
                Surface(color = Color(0xFF17171B), shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, Line)) {
                    SelectionContainer {
                        Text(
                            approval.detail,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            color = Color(0xFFDADAE0),
                            modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState()).padding(12.dp),
                        )
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = { onAnswer(false) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                        Text("Mana karo")
                    }
                    Button(
                        onClick = { onAnswer(true) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AccentGreen, contentColor = Color(0xFF111815)),
                    ) {
                        Text("Allow", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

/** Tiny wrapper for smooth fade/scale transition on dynamic labels. */
@Composable
fun AnimatedLabel(text: String, content: @Composable (String) -> Unit) {
    AnimatedContent(
        targetState = text,
        transitionSpec = { (fadeIn(tween(180)) + scaleIn(initialScale = 0.96f)) togetherWith (fadeOut(tween(140)) + scaleOut(targetScale = 0.96f)) },
        label = "animatedLabel",
    ) { content(it) }
}

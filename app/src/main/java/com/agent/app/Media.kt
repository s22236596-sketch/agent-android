package com.agent.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.util.LruCache
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private val cache = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.byteCount
}

private fun load(context: android.content.Context, source: String, kind: Kind, side: Int): Bitmap {
    val key = "$source@$side"
    cache.get(key)?.let { return it }
    val bitmap = when {
        source.startsWith("http") -> {
            val data = Net.request(source, maxBytes = 6_000_000, publicOnly = true).body
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > side) sample *= 2
            checkNotNull(BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample }))
        }
        kind == Kind.VIDEO -> {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(source)
                val frame = checkNotNull(r.getFrameAtTime(0))
                val scale = minOf(1f, side.toFloat() / maxOf(frame.width, frame.height))
                Bitmap.createScaledBitmap(frame, (frame.width * scale).toInt(), (frame.height * scale).toInt(), true)
            } finally {
                r.release()
            }
        }
        else -> Files.decode(File(source), side)
    }
    cache.put(key, bitmap)
    return bitmap
}

/** Local file or web image, decoded off the main thread, with a visible fallback. */
@Composable
fun Picture(source: String, modifier: Modifier, kind: Kind = Kind.IMAGE, side: Int = 640, scale: ContentScale = ContentScale.Crop) {
    val context = LocalContext.current
    val result by produceState<Result<Bitmap>?>(null, source, side) {
        value = withContext(Dispatchers.IO) { runCatching { load(context, source, kind, side) } }
    }
    Box(modifier.background(Color(0xFF2F2F33)), contentAlignment = Alignment.Center) {
        val bitmap = result?.getOrNull()
        when {
            bitmap != null -> Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = scale)
            result == null -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            else -> Icon(Icons.Default.BrokenImage, "Image load fail")
        }
    }
}

fun sizeText(bytes: Long) = if (bytes >= 1_000_000) "%.1f MB".format(bytes / 1e6) else "${maxOf(1, bytes / 1000)} KB"
fun timeText(ms: Long) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)

@Composable
fun AttachmentCard(a: Att, onOpen: () -> Unit, onRemove: (() -> Unit)? = null) {
    Surface(color = Color(0xFF333337), shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, Color(0xFF45454A)),
        modifier = Modifier.width(210.dp).clickable(onClick = onOpen)) {
        Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
            val box = Modifier.size(44.dp)
            if (a.kind == Kind.IMAGE || a.kind == Kind.VIDEO) Picture(a.path, box, a.kind, 160)
            else Box(box, contentAlignment = Alignment.Center) {
                Icon(
                    when (a.kind) {
                        Kind.AUDIO -> Icons.Default.GraphicEq
                        Kind.PDF, Kind.DOC, Kind.TEXT -> Icons.Default.Description
                        Kind.ZIP -> Icons.Default.FolderZip
                        else -> Icons.AutoMirrored.Filled.InsertDriveFile
                    }, a.kind.name,
                )
            }
            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                Text(a.name, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                Text(
                    a.kind.name + " • " + sizeText(a.size) + if (a.durationMs > 0) " • " + timeText(a.durationMs) else "",
                    fontSize = 11.sp, color = Color(0xFFA5A5AA), maxLines = 1,
                )
            }
            if (onRemove != null) IconButton(onClick = onRemove, modifier = Modifier.size(32.dp)) { Icon(Icons.Default.Close, "Remove", Modifier.size(16.dp)) }
        }
    }
}

@Composable
private fun FullScreen(title: String, close: () -> Unit, action: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(close) { Icon(Icons.Default.Close, "Close") }
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    action()
                }
                content()
            }
        }
    }
}

@Composable
private fun Zoomable(source: String) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Box(Modifier.fillMaxSize().pointerInput(Unit) {
        detectTransformGestures { _, pan, zoom, _ ->
            scale = (scale * zoom).coerceIn(1f, 6f)
            offset = if (scale == 1f) Offset.Zero else offset + pan
        }
    }) {
        Picture(source, Modifier.fillMaxSize().graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
            side = 2048, scale = ContentScale.Fit)
    }
}

@Composable
fun WebImageViewer(url: String, title: String, page: String, close: () -> Unit) {
    val links = LocalUriHandler.current
    FullScreen(title, close, { if (page.isNotEmpty()) TextButton({ links.openUri(page) }) { Text("Source") } }) { Zoomable(url) }
}

@Composable
fun Viewer(a: Att, close: () -> Unit) {
    val context = LocalContext.current
    val external = @Composable {
        TextButton({
            runCatching {
                val uri = FileProvider.getUriForFile(context, "com.agent.app.files", File(a.path))
                context.startActivity(Intent.createChooser(
                    Intent(Intent.ACTION_VIEW).setDataAndType(uri, a.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), a.name))
            }.onFailure { Diag.log("open file", it) }
            Unit
        }) { Text("Open with") }
    }
    if (!File(a.path).exists()) {
        AlertDialog(close, confirmButton = { TextButton(close) { Text("OK") } }, text = { Text("File ab storage mein nahi hai") })
        return
    }
    FullScreen(a.name, close, external) {
        when (a.kind) {
            Kind.IMAGE -> Zoomable(a.path)
            Kind.VIDEO -> AndroidView(
                factory = { c ->
                    VideoView(c).apply {
                        setMediaController(MediaController(c).also { it.setAnchorView(this) })
                        setVideoURI(Uri.fromFile(File(a.path)))
                        start()
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
            Kind.AUDIO -> AudioPlayer(a)
            Kind.PDF -> {
                val pages by produceState<List<Bitmap>?>(null) {
                    value = withContext(Dispatchers.IO) { runCatching { Files.pdfPages(File(a.path), 20, 1000) }.getOrDefault(emptyList()) }
                }
                LazyColumn {
                    items(pages.orEmpty()) { Image(it.asImageBitmap(), null, Modifier.fillMaxWidth().padding(4.dp), contentScale = ContentScale.FillWidth) }
                    item { if (pages == null) CircularProgressIndicator() else if (pages!!.isEmpty()) Text("Preview nahi ban saka", Modifier.padding(16.dp)) }
                }
            }
            else -> {
                val text by produceState<String?>(null) {
                    value = withContext(Dispatchers.IO) {
                        val x = Files.extract(context, a, 20000)
                        x.text.ifBlank { x.note ?: "Preview supported nahi hai" }
                    }
                }
                SelectionContainer { Text(text ?: "Loading…", fontSize = 13.sp, modifier = Modifier.verticalScroll(rememberScrollState()).padding(12.dp)) }
            }
        }
    }
}

@Composable
private fun AudioPlayer(a: Att) {
    val player = remember(a.path) { runCatching { MediaPlayer().apply { setDataSource(a.path); prepare() } }.getOrNull() }
    var playing by remember { mutableStateOf(false) }
    DisposableEffect(player) {
        player?.setOnCompletionListener { playing = false }
        onDispose { player?.release() }
    }
    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (player == null) Text("Ye audio play nahi ho sakta")
        else {
            Text(timeText(player.duration.toLong()), fontWeight = FontWeight.SemiBold)
            FilledIconButton(onClick = {
                if (playing) player.pause() else player.start()
                playing = !playing
            }) { Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Play") }
        }
    }
}

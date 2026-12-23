package com.agent.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

sealed interface Block {
    data class Prose(val text: String) : Block
    data class Code(val lang: String, val code: String) : Block
    data class Table(val rows: List<List<String>>) : Block
}

object Md {
    private fun cells(line: String) = line.trim().removePrefix("|").removeSuffix("|").split('|').map { it.trim() }

    /** Splits into blocks. An unclosed fence (still streaming) renders as a code card. */
    fun parse(source: String): List<Block> {
        val out = mutableListOf<Block>()
        val buffer = mutableListOf<String>()
        var lang: String? = null
        var table = false
        fun flush() {
            val l = lang
            if (l != null) out += Block.Code(l, buffer.joinToString("\n"))
            else if (table) out += Block.Table(buffer.map(::cells).filterNot { row -> row.all { it.matches(Regex(":?-+:?")) } })
            else if (buffer.any { it.isNotBlank() }) out += Block.Prose(buffer.joinToString("\n").trim('\n'))
            buffer.clear()
        }
        for (line in source.split('\n')) {
            val trimmed = line.trimStart()
            if (trimmed.startsWith("```")) {
                flush()
                table = false
                lang = if (lang == null) trimmed.removePrefix("```").trim() else null
                continue
            }
            if (lang == null) {
                val row = trimmed.startsWith("|")
                if (row != table) { flush(); table = row }
                // A blank line ends a paragraph so images can be placed between sections.
                if (line.isBlank()) { flush(); continue }
            }
            buffer += line
        }
        flush()
        return out
    }
}

private val INLINE = Regex("\\*\\*(.+?)\\*\\*|`([^`]+)`|\\[([^\\]]+)]\\((https?://[^)\\s]+)\\)|(https?://[^\\s)\\]]+)")
private val LinkColor = Color(0xFF8AB4F8)

fun styled(line: String): AnnotatedString = buildAnnotatedString {
    var last = 0
    fun link(label: String, url: String) {
        withLink(LinkAnnotation.Url(url, TextLinkStyles(SpanStyle(color = LinkColor, textDecoration = TextDecoration.Underline)))) { append(label) }
    }
    for (m in INLINE.findAll(line)) {
        append(line.substring(last, m.range.first))
        val g = m.groups
        when {
            g[1] != null -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(g[1]!!.value) }
            g[2] != null -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = Color(0xFF3A3A3D))) { append(g[2]!!.value) }
            g[3] != null -> link(g[3]!!.value, g[4]!!.value)
            else -> link(g[5]!!.value, g[5]!!.value)
        }
        last = m.range.last + 1
    }
    append(line.substring(last))
}

@Composable
fun BlockView(block: Block) {
    when (block) {
        is Block.Code -> CodeCard(block)
        is Block.Table -> SelectionContainer {
            Column(Modifier.horizontalScroll(rememberScrollState())) {
                block.rows.forEachIndexed { r, row ->
                    Row {
                        row.forEach { cell ->
                            Text(
                                styled(cell), fontSize = 13.sp, fontWeight = if (r == 0) FontWeight.SemiBold else null,
                                modifier = Modifier.width(140.dp).border(0.5.dp, Color(0xFF3A3A3D)).padding(6.dp),
                            )
                        }
                    }
                }
            }
        }
        is Block.Prose -> SelectionContainer {
            Column {
                block.text.split('\n').forEach { line ->
                    val level = line.takeWhile { it == '#' }.length
                    when {
                        level in 1..6 && line.getOrNull(level) == ' ' -> Text(
                            styled(line.drop(level + 1)), fontWeight = FontWeight.SemiBold,
                            fontSize = if (level <= 2) 19.sp else 17.sp, modifier = Modifier.padding(top = 4.dp),
                        )
                        line.trimStart().startsWith("- ") || line.trimStart().startsWith("* ") ->
                            Text(styled("•  " + line.trimStart().drop(2)), Modifier.padding(start = 4.dp))
                        else -> Text(styled(line))
                    }
                }
            }
        }
    }
}

@Composable
fun Markdown(text: String) {
    val blocks = remember(text) { Md.parse(text) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { blocks.forEach { BlockView(it) } }
}

private val TOKEN = Regex(
    "(//[^\\n]*|#[^\\n]*|/\\*[\\s\\S]*?\\*/)|(\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*')|\\b(\\d+(?:\\.\\d+)?)\\b|" +
        "\\b(fun|val|var|class|object|interface|def|import|from|return|if|else|elif|for|while|when|switch|case|break|continue|public|private|protected|static|final|void|int|const|let|function|new|try|catch|finally|throw|true|false|null|None|True|False|async|await|package|override|suspend|in|is|not|and|or|fn|struct|impl|SELECT|FROM|WHERE)\\b"
)

private fun highlight(code: String, lang: String): AnnotatedString = buildAnnotatedString {
    append(code)
    if (code.length > 20_000) return@buildAnnotatedString
    val hashComments = lang.lowercase() in setOf("python", "py", "sh", "bash", "yaml", "yml", "toml", "ruby")
    for (m in TOKEN.findAll(code)) {
        val color = when {
            m.groups[1] != null -> if (m.value.startsWith("#") && !hashComments) continue else Color(0xFF7F8C8D)
            m.groups[2] != null -> Color(0xFF9CCC65)
            m.groups[3] != null -> Color(0xFFFFB74D)
            else -> Color(0xFF82AAFF)
        }
        addStyle(SpanStyle(color = color), m.range.first, m.range.last + 1)
    }
}

@Composable
private fun CodeCard(block: Block.Code) {
    val context = LocalContext.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    var numbers by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) runCatching { context.contentResolver.openOutputStream(uri)!!.use { it.write(block.code.toByteArray()) } }
            .onFailure { Diag.log("save code", it) }
    }
    val lines = remember(block.code) { block.code.split('\n') }
    val long = lines.size > 18
    val shown = if (long && !expanded) lines.take(18).joinToString("\n") else block.code
    val colored = remember(shown, block.lang) { highlight(shown, block.lang) }
    Surface(color = Color(0xFF161618), shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, Color(0xFF3A3A3D))) {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(block.lang.ifEmpty { "code" }, fontSize = 12.sp, color = Color(0xFF9A9A9F), modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("code", block.code))
                }) { Text("Copy", fontSize = 12.sp) }
                Box {
                    TextButton(onClick = { menu = true }) { Text("⋯") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Share") }, { menu = false; share(context, block.code) })
                        DropdownMenuItem({ Text("Save file") }, { menu = false; save.launch("code.${block.lang.filter { it.isLetterOrDigit() }.ifEmpty { "txt" }}") })
                        DropdownMenuItem({ Text(if (numbers) "Hide line numbers" else "Line numbers") }, { menu = false; numbers = !numbers })
                    }
                }
            }
            Row(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
                if (numbers) Text(
                    (1..shown.count { it == '\n' } + 1).joinToString("\n"), fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp, color = Color(0xFF6A6A70), modifier = Modifier.padding(end = 10.dp),
                )
                SelectionContainer {
                    Text(colored, fontFamily = FontFamily.Monospace, fontSize = 13.sp, softWrap = false,
                        modifier = Modifier.horizontalScroll(rememberScrollState()))
                }
            }
            if (long) TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Collapse" else "Show all ${lines.size} lines", fontSize = 12.sp) }
        }
    }
}

fun share(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, "Share"))
}

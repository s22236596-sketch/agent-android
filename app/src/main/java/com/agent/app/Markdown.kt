package com.agent.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private sealed interface Block {
    data class Prose(val text: String) : Block
    data class Code(val lang: String, val code: String) : Block
    data class Table(val text: String) : Block
}

/** Line based splitter. An unclosed fence (still streaming) renders as a code card. */
private fun parse(source: String): List<Block> {
    val out = mutableListOf<Block>()
    val buffer = StringBuilder()
    var lang: String? = null
    var table = false
    fun flush() {
        val text = buffer.toString().trimEnd('\n')
        buffer.clear()
        if (lang != null) out += Block.Code(lang!!, text)
        else if (table) out += Block.Table(text)
        else if (text.isNotBlank()) out += Block.Prose(text)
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
            val isRow = trimmed.startsWith("|")
            if (isRow != table) { flush(); table = isRow }
        }
        buffer.append(line).append('\n')
    }
    flush()
    return out
}

private val INLINE = Regex("\\*\\*(.+?)\\*\\*|`([^`]+)`")

private fun styled(line: String): AnnotatedString = buildAnnotatedString {
    var last = 0
    for (m in INLINE.findAll(line)) {
        append(line.substring(last, m.range.first))
        val bold = m.groups[1]?.value
        if (bold != null) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(bold) }
        else withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = Color(0xFF3A3A3D))) { append(m.groups[2]!!.value) }
        last = m.range.last + 1
    }
    append(line.substring(last))
}

@Composable
fun Markdown(text: String) {
    val blocks = remember(text) { parse(text) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        blocks.forEach { block ->
            when (block) {
                is Block.Code -> CodeCard(block)
                is Block.Table -> Text(
                    block.text, fontFamily = FontFamily.Monospace, fontSize = 13.sp, softWrap = false,
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                )
                is Block.Prose -> SelectionContainer {
                    Column {
                        block.text.split('\n').forEach { line ->
                            val level = line.takeWhile { it == '#' }.length
                            when {
                                level in 1..6 && line.getOrNull(level) == ' ' ->
                                    Text(styled(line.drop(level + 1)), fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                                line.startsWith("- ") || line.startsWith("* ") -> Text(styled("•  " + line.drop(2)))
                                else -> Text(styled(line))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CodeCard(block: Block.Code) {
    val context = LocalContext.current
    Surface(color = Color(0xFF161618), shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, Color(0xFF3A3A3D))) {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(block.lang.ifEmpty { "code" }, fontSize = 12.sp, color = Color(0xFF9A9A9F), modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("code", block.code))
                }) { Text("Copy", fontSize = 12.sp) }
                TextButton(onClick = { share(context, block.code) }) { Text("Share", fontSize = 12.sp) }
            }
            SelectionContainer {
                Text(
                    block.code, fontFamily = FontFamily.Monospace, fontSize = 13.sp, softWrap = false,
                    modifier = Modifier.horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                )
            }
        }
    }
}

private fun share(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, "Share code"))
}

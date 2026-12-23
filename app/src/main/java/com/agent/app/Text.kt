package com.agent.app

import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/** Pure JVM text extraction, unit tested off-device. */
object Text {
    private val TEXT_EXT = setOf(
        "txt", "md", "csv", "json", "xml", "log", "kt", "kts", "java", "py", "js", "ts", "html", "css", "sh", "gradle",
        "yaml", "yml", "toml", "ini", "properties", "c", "cpp", "h", "rs", "go", "sql", "tsv",
    )

    fun isTextName(name: String) = name.substringAfterLast('.', "").lowercase() in TEXT_EXT

    fun read(input: InputStream, limit: Int): String = input.use {
        val reader = it.reader()
        val buffer = CharArray(limit)
        var n = 0
        while (n < limit) {
            val got = reader.read(buffer, n, limit - n)
            if (got < 0) break
            n += got
        }
        String(buffer, 0, n)
    }

    fun xmlToText(xml: String): String = xml
        .replace(Regex("</w:p>"), "\n")
        .replace(Regex("<w:tab/>"), "\t")
        .replace(Regex("<[^>]+>"), "")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    fun docx(file: File, limit: Int): String = ZipFile(file).use { zip ->
        val entry = requireNotNull(zip.getEntry("word/document.xml")) { "Valid DOCX nahi hai" }
        xmlToText(read(zip.getInputStream(entry), limit * 8)).trim().take(limit)
    }

    /** Lists entries and reads text ones into memory only. Nothing is written or executed. */
    fun zip(file: File, limit: Int): String = ZipFile(file).use { zip ->
        val entries = zip.entries().asSequence().filter { !it.isDirectory }.take(200).toList()
        val out = StringBuilder("ZIP contents (${entries.size} files):\n")
        entries.forEach { e ->
            val sizeLabel = if (e.size >= 0) "${e.size} bytes" else "unknown size"
            out.append("- ").append(e.name).append(" (").append(sizeLabel).append(")\n")
        }
        for (e in entries) {
            val room = limit - out.length
            if (room < 200) break
            if (isTextName(e.name)) out.append("\n--- ").append(e.name).append(" ---\n").append(read(zip.getInputStream(e), minOf(room, 4000)))
        }
        out.toString().take(limit)
    }
}

object Wav {
    fun header(dataSize: Int, rate: Int = 16000): ByteArray = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()); putInt(36 + dataSize); put("WAVEfmt ".toByteArray()); putInt(16)
        putShort(1); putShort(1); putInt(rate); putInt(rate * 2); putShort(2); putShort(16)
        put("data".toByteArray()); putInt(dataSize)
    }.array()

    fun to16kMono(pcm: ByteArray, rate: Int, channels: Int, maxSeconds: Int): ByteArray {
        if (pcm.isEmpty() || rate <= 0 || channels <= 0 || maxSeconds <= 0) return ByteArray(0)
        val samples = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val frames = samples.limit() / channels
        if (frames <= 0) return ByteArray(0)
        val outFrames = minOf((frames.toLong() * 16000 / rate).toInt(), 16000 * maxSeconds)
        if (outFrames <= 0) return ByteArray(0)
        val out = ByteBuffer.allocate(outFrames * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until outFrames) {
            val src = minOf((i.toLong() * rate / 16000).toInt(), frames - 1)
            var sum = 0
            for (c in 0 until channels) sum += samples.get(src * channels + c)
            out.putShort((sum / channels).toShort())
        }
        return out.array()
    }
}

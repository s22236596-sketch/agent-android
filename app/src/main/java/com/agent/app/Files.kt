package com.agent.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile

/** What the model can actually receive from one attachment. */
data class Extracted(val text: String = "", val images: List<String> = emptyList(), val audio: String? = null, val note: String? = null)

object Files {
    private const val MB = 1_000_000L

    fun dir(context: Context) = File(context.filesDir, "attachments").apply { mkdirs() }

    fun kindOf(name: String, mime: String): Kind {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when {
            mime.startsWith("image/") -> Kind.IMAGE
            mime.startsWith("video/") -> Kind.VIDEO
            mime.startsWith("audio/") -> Kind.AUDIO
            ext == "pdf" -> Kind.PDF
            ext == "docx" || ext == "doc" -> Kind.DOC
            ext == "zip" -> Kind.ZIP
            mime.startsWith("text/") || Text.isTextName(name) -> Kind.TEXT
            else -> Kind.OTHER
        }
    }

    /** Copies a picked file into private storage, enforcing size limits while copying. */
    fun import(context: Context, uri: Uri, displayName: String? = null): Att {
        val resolver = context.contentResolver
        val name = displayName
            ?: resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
            ?: uri.lastPathSegment ?: "file"
        val ext = name.substringAfterLast('.', "").lowercase().filter { it.isLetterOrDigit() }.take(8)
        val mime = resolver.getType(uri) ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        val kind = kindOf(name, mime)
        val limit = if (kind == Kind.VIDEO) 300 * MB else 50 * MB
        val target = File(dir(context), UUID.randomUUID().toString() + if (ext.isEmpty()) "" else ".$ext")
        var total = 0L
        try {
            checkNotNull(resolver.openInputStream(uri)) { "File khul nahi rahi" }.use { input ->
                target.outputStream().use { out ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= limit) { "File ${limit / MB} MB se badi hai" }
                        out.write(buffer, 0, n)
                    }
                }
            }
        } catch (t: Throwable) {
            target.delete()
            throw t
        }
        val duration = if (kind == Kind.VIDEO || kind == Kind.AUDIO) duration(target) else 0
        return Att(target.absolutePath, name, mime, kind, total, duration)
    }

    private fun duration(file: File): Long = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(file.absolutePath)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0
        } finally {
            r.release()
        }
    }.getOrDefault(0)

    fun extract(context: Context, a: Att, limit: Int, query: String = ""): Extracted = try {
        val file = File(a.path)
        when (a.kind) {
            Kind.TEXT -> Extracted(Text.read(file.inputStream(), limit))
            Kind.PDF -> pdf(context, file, limit)
            Kind.DOC -> if (a.name.endsWith(".docx", true)) Extracted(Text.docx(file, limit))
                else Extracted(note = "Purana .doc format nahi padha ja sakta, DOCX ya PDF bhejo")
            Kind.ZIP -> Extracted(Text.zip(file, limit, query))
            Kind.IMAGE -> Extracted(images = listOfNotNull(jpeg(context, decode(file, 1024))))
            Kind.VIDEO -> video(context, file, a.durationMs)
            Kind.AUDIO -> Extracted(audio = toWav(context, file), note = if (a.durationMs > 30_000) "Sirf pehle 30 second sune gaye" else null)
            Kind.OTHER -> Extracted(note = "Is format ka content nahi padha ja sakta")
        }
    } catch (t: Throwable) {
        Diag.log("extract ${a.kind}", t)
        Extracted(note = "Content extract nahi hua: ${t.message ?: t.javaClass.simpleName}")
    }

    private fun pdf(context: Context, file: File, limit: Int): Extracted {
        PDFBoxResourceLoader.init(context.applicationContext)
        val text = PDDocument.load(file).use { doc ->
            val stripper = PDFTextStripper()
            stripper.endPage = minOf(doc.numberOfPages, 40)
            stripper.getText(doc).trim()
        }
        if (text.isNotEmpty()) return Extracted(text.take(limit))
        // Scanned document: let the vision encoder read page images instead.
        val pages = pdfPages(file, 2, 1024).mapNotNull { jpeg(context, it) }
        return Extracted(images = pages, note = "PDF mein text nahi tha, pehle ${pages.size} page image ki tarah dekhe gaye")
    }

    fun pdfPages(file: File, max: Int, width: Int): List<Bitmap> =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { renderer ->
                (0 until minOf(renderer.pageCount, max)).mapNotNull { i ->
                    renderer.openPage(i).use { page ->
                        if (page.width <= 0 || page.height <= 0) return@use null
                        val targetW = maxOf(1, width)
                        val targetH = maxOf(1, targetW * page.height / page.width)
                        val bitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bitmap
                    }
                }
            }
        }

    fun decode(file: File, maxSide: Int): Bitmap {
        if (Build.VERSION.SDK_INT >= 28) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val scale = minOf(1f, maxSide.toFloat() / maxOf(info.size.width, info.size.height))
                decoder.setTargetSize(maxOf(1, (info.size.width * scale).toInt()), maxOf(1, (info.size.height * scale).toInt()))
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
        return checkNotNull(BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })) { "Image decode nahi hui" }
    }

    private fun jpeg(context: Context, bitmap: Bitmap): String {
        val file = File(context.cacheDir, "frame-${UUID.randomUUID()}.jpg")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        return file.absolutePath
    }

    private fun video(context: Context, file: File, durationMs: Long): Extracted {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(file.absolutePath)
            val timestamps = if (durationMs > 0) (0 until 4).map { i -> durationMs * 1000 * (2 * i + 1) / 8 } else listOf(0L)
            val frames = timestamps.mapNotNull { ts ->
                r.getFrameAtTime(ts, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { f ->
                    val maxSide = maxOf(f.width, f.height)
                    if (maxSide <= 0) {
                        f.recycle()
                        return@let null
                    }
                    val scale = minOf(1f, 768f / maxSide)
                    val scaled = Bitmap.createScaledBitmap(f, maxOf(1, (f.width * scale).toInt()), maxOf(1, (f.height * scale).toInt()), true)
                    val path = jpeg(context, scaled)
                    if (scaled !== f) f.recycle()
                    scaled.recycle()
                    path
                }
            }
            return Extracted(images = frames, note = "Video ke ${frames.size} frames dekhe gaye, awaaz nahi suni gayi")
        } finally {
            r.release()
        }
    }

    /** Decodes any platform-supported audio into 16 kHz mono WAV, max 30 seconds. */
    private fun toWav(context: Context, file: File): String {
        if (file.name.endsWith(".wav", true)) return file.absolutePath
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            val track = (0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/")
            }
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val pcm = ByteArrayOutputStream()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var idle = 0
            while (idle < 200 && pcm.size() < rate * channels * 2 * 30) {
                if (!inputDone) {
                    val index = decoder.dequeueInputBuffer(5000)
                    if (index >= 0) {
                        val n = extractor.readSampleData(decoder.getInputBuffer(index)!!, 0)
                        if (n < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(index, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val out = decoder.dequeueOutputBuffer(info, 5000)
                if (out >= 0) {
                    idle = 0
                    val chunk = ByteArray(info.size)
                    decoder.getOutputBuffer(out)!!.apply { position(info.offset); get(chunk) }
                    pcm.write(chunk)
                    decoder.releaseOutputBuffer(out, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                } else if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    rate = decoder.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = decoder.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else idle++
            }
            val mono = Wav.to16kMono(pcm.toByteArray(), rate, channels, 30)
            val target = File(context.cacheDir, "audio-${UUID.randomUUID()}.wav")
            target.writeBytes(Wav.header(mono.size) + mono)
            return target.absolutePath
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }
}

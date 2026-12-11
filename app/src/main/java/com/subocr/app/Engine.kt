package com.subocr.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

const val APP_NAME = "Hsub Extractor"

data class Cue(val startMs: Long, val endMs: Long, val text: String)

data class Area(val xPct: Float, val yPct: Float, val wPct: Float, val hPct: Float)

// script: 0 = Latin, 1 = Japanese, 2 = Chinese, 3 = Korean, 4 = Devanagari
class LangDef(val name: String, val script: Int)

val LANGS = listOf(
    LangDef("English", 0),
    LangDef("Spanish", 0),
    LangDef("French", 0),
    LangDef("German", 0),
    LangDef("Portuguese", 0),
    LangDef("Italian", 0),
    LangDef("Dutch", 0),
    LangDef("Swedish", 0),
    LangDef("Polish", 0),
    LangDef("Czech", 0),
    LangDef("Romanian", 0),
    LangDef("Turkish", 0),
    LangDef("Indonesian", 0),
    LangDef("Malay", 0),
    LangDef("Filipino", 0),
    LangDef("Vietnamese", 0),
    LangDef("Japanese", 1),
    LangDef("Chinese", 2),
    LangDef("Korean", 3),
    LangDef("Hindi", 4),
    LangDef("Marathi", 4),
    LangDef("Nepali", 4)
)

private class FastUnavailable(msg: String) : Exception(msg)

private class CueBuilder(val startMs: Long) {
    val votes = HashMap<String, Int>()
    fun add(t: String) {
        votes[t] = (votes[t] ?: 0) + 1
    }
    fun best(): String = votes.maxByOrNull { it.value }?.key ?: ""
}

private fun makeRecognizer(script: Int): TextRecognizer = when (script) {
    1 -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
    2 -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    3 -> TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
    4 -> TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
    else -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
}

private fun norm(s: String): String = s.lowercase().filter { it.isLetterOrDigit() }

private fun clean(s: String): String =
    s.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")

private fun levenshtein(a: String, b: String): Int {
    var prev = IntArray(b.length + 1) { it }
    var cur = IntArray(b.length + 1)
    for (i in 1..a.length) {
        cur[0] = i
        for (j in 1..b.length) {
            val c = if (a[i - 1] == b[j - 1]) 0 else 1
            cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + c)
        }
        val t = prev
        prev = cur
        cur = t
    }
    return prev[b.length]
}

private fun similar(a: String, b: String): Boolean {
    if (a == b) return true
    val m = maxOf(a.length, b.length)
    if (m == 0) return true
    return 1.0 - levenshtein(a, b).toDouble() / m >= 0.75
}

private fun signature(bmp: Bitmap): IntArray {
    val small = Bitmap.createScaledBitmap(bmp, 96, 24, true)
    val px = IntArray(96 * 24)
    small.getPixels(px, 0, 96, 0, 0, 96, 24)
    if (small !== bmp) small.recycle()
    return IntArray(px.size) {
        val p = px[it]
        (((p shr 16) and 255) * 30 + ((p shr 8) and 255) * 59 + (p and 255) * 11) / 100
    }
}

private fun sigDiff(a: IntArray, b: IntArray): Double {
    var s = 0L
    for (i in a.indices) s += abs(a[i] - b[i])
    return s.toDouble() / a.size
}

private fun normArea(a: Area): Area {
    val w = a.wPct.coerceIn(1f, 100f)
    val h = a.hPct.coerceIn(1f, 100f)
    return Area(a.xPct.coerceIn(0f, 100f - w), a.yPct.coerceIn(0f, 100f - h), w, h)
}

// Reads text from a cropped subtitle image. Skips OCR when the image barely changed.
private class Reader(val recognizer: TextRecognizer) {
    private var lastSig: IntArray? = null
    private var lastText = ""

    suspend fun read(crop: Bitmap): String {
        val sig = signature(crop)
        val ls = lastSig
        if (ls != null && sigDiff(ls, sig) < 3.0) return lastText
        val res = recognizer.process(InputImage.fromBitmap(crop, 0)).await()
        val text = clean(res.text)
        lastSig = sig
        lastText = text
        return text
    }
}

// Turns a stream of (time, text) samples into subtitle cues.
private class Merger(from: Long) {
    val cues = ArrayList<Cue>()
    var samples = 0
        private set
    private var current: CueBuilder? = null
    private var curKey = ""
    private var prevT = from

    val lastT: Long get() = prevT

    fun pending(): Int = if (current != null) 1 else 0

    fun add(t: Long, text: String) {
        samples++
        val key = norm(text)
        val boundary = (prevT + t) / 2
        val cur = current
        if (key.length < 2) {
            if (cur != null) {
                cues.add(Cue(cur.startMs, boundary, cur.best()))
                current = null
            }
        } else if (cur != null && similar(curKey, key)) {
            cur.add(text)
            curKey = key
        } else {
            if (cur != null) cues.add(Cue(cur.startMs, boundary, cur.best()))
            val b = CueBuilder(boundary)
            b.add(text)
            current = b
            curKey = key
        }
        prevT = t
    }

    fun finish(to: Long, intervalMs: Long): List<Cue> {
        val last = current
        if (last != null) {
            cues.add(Cue(last.startMs, minOf(to, prevT + intervalMs / 2), last.best()))
            current = null
        }
        return cues.map { c ->
            if (c.endMs <= c.startMs) c.copy(endMs = c.startMs + 300) else c
        }
    }
}

private fun cropBitmap(frame: Bitmap, area: Area): Bitmap {
    val a = normArea(area)
    val fw = frame.width
    val fh = frame.height
    val cx = (fw * a.xPct / 100f).toInt().coerceIn(0, fw - 1)
    val cy = (fh * a.yPct / 100f).toInt().coerceIn(0, fh - 1)
    val cw = (fw * a.wPct / 100f).toInt().coerceIn(1, fw - cx)
    val ch = (fh * a.hPct / 100f).toInt().coerceIn(1, fh - cy)
    return Bitmap.createBitmap(frame, cx, cy, cw, ch)
}

// Converts only the selected area of a decoded YUV frame into a Bitmap.
private fun cropFromImage(image: Image, rotation: Int, a: Area): Bitmap {
    val rect = image.cropRect
    val srcW = rect.width()
    val srcH = rect.height()
    val rot = ((rotation % 360) + 360) % 360
    val dispW = if (rot == 90 || rot == 270) srcH else srcW
    val dispH = if (rot == 90 || rot == 270) srcW else srcH

    val cx = (dispW * a.xPct / 100f).toInt().coerceIn(0, dispW - 1)
    val cy = (dispH * a.yPct / 100f).toInt().coerceIn(0, dispH - 1)
    val cw = (dispW * a.wPct / 100f).toInt().coerceIn(1, dispW - cx)
    val ch = (dispH * a.hPct / 100f).toInt().coerceIn(1, dispH - cy)

    val yP = image.planes[0]
    val uP = image.planes[1]
    val vP = image.planes[2]
    val yBuf = yP.buffer
    val uBuf = uP.buffer
    val vBuf = vP.buffer
    val yRs = yP.rowStride
    val yPs = yP.pixelStride
    val uRs = uP.rowStride
    val uPs = uP.pixelStride
    val vRs = vP.rowStride
    val vPs = vP.pixelStride

    val out = IntArray(cw * ch)
    var o = 0
    for (dy in 0 until ch) {
        val fy = cy + dy
        for (dx in 0 until cw) {
            val fx = cx + dx
            val sx: Int
            val sy: Int
            when (rot) {
                90 -> {
                    sx = fy
                    sy = srcH - 1 - fx
                }
                180 -> {
                    sx = srcW - 1 - fx
                    sy = srcH - 1 - fy
                }
                270 -> {
                    sx = srcW - 1 - fy
                    sy = fx
                }
                else -> {
                    sx = fx
                    sy = fy
                }
            }
            val px = sx + rect.left
            val py = sy + rect.top
            val yv = yBuf.get(py * yRs + px * yPs).toInt() and 0xFF
            val u = (uBuf.get((py shr 1) * uRs + (px shr 1) * uPs).toInt() and 0xFF) - 128
            val v = (vBuf.get((py shr 1) * vRs + (px shr 1) * vPs).toInt() and 0xFF) - 128
            val yy = max(0, yv - 16) * 298
            val r = ((yy + 409 * v + 128) shr 8).coerceIn(0, 255)
            val g = ((yy - 100 * u - 208 * v + 128) shr 8).coerceIn(0, 255)
            val b = ((yy + 516 * u + 128) shr 8).coerceIn(0, 255)
            out[o++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
    val bmp = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
    bmp.setPixels(out, 0, cw, 0, 0, cw, ch)
    return bmp
}

// Fast path: sequential hardware/software decode, OCR only on sampled frames.
private suspend fun fastScan(
    context: Context,
    info: VideoInfo,
    area: Area,
    reader: Reader,
    merger: Merger,
    intervalMs: Long,
    from: Long,
    to: Long,
    onProgress: (Float, Int) -> Unit
) {
    val a = normArea(area)
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
        extractor.setDataSource(context, info.uri, null)

        var track = -1
        var format: MediaFormat? = null
        for (k in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(k)
            val m = f.getString(MediaFormat.KEY_MIME) ?: ""
            if (m.startsWith("video/")) {
                track = k
                format = f
                break
            }
        }
        val vf = format ?: throw FastUnavailable("no video track")
        extractor.selectTrack(track)
        val mime = vf.getString(MediaFormat.KEY_MIME) ?: throw FastUnavailable("no mime")
        val rotation = if (vf.containsKey(MediaFormat.KEY_ROTATION)) vf.getInteger(MediaFormat.KEY_ROTATION) else 0

        val c = MediaCodec.createDecoderByType(mime)
        codec = c
        vf.setInteger(
            MediaFormat.KEY_COLOR_FORMAT,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
        )
        c.configure(vf, null, null, 0)
        c.start()
        extractor.seekTo(from * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

        val bi = MediaCodec.BufferInfo()
        val intervalUs = intervalMs * 1000
        val toUs = to * 1000
        val span = max(1L, to - from)
        var nextUs = from * 1000
        var inputDone = false
        var outputDone = false
        var fed = 0
        var stall = 0

        while (!outputDone) {
            currentCoroutineContext().ensureActive()

            if (!inputDone) {
                val inIdx = c.dequeueInputBuffer(5_000)
                if (inIdx >= 0) {
                    val buf = c.getInputBuffer(inIdx) ?: throw FastUnavailable("no input buffer")
                    val size = extractor.readSampleData(buf, 0)
                    if (size < 0) {
                        c.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        c.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                        fed++
                    }
                }
            }

            val outIdx = c.dequeueOutputBuffer(bi, 5_000)
            if (outIdx >= 0) {
                stall = 0
                val pts = bi.presentationTimeUs
                val eos = (bi.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                if (bi.size > 0 && pts >= nextUs && pts <= toUs) {
                    val image = c.getOutputImage(outIdx)
                    if (image == null || image.format != ImageFormat.YUV_420_888) {
                        image?.close()
                        c.releaseOutputBuffer(outIdx, false)
                        throw FastUnavailable("unsupported frame format")
                    }
                    val crop = try {
                        cropFromImage(image, rotation, a)
                    } finally {
                        image.close()
                    }
                    c.releaseOutputBuffer(outIdx, false)

                    val text = reader.read(crop)
                    crop.recycle()
                    merger.add(pts / 1000, text)
                    nextUs = max(nextUs + intervalUs, pts + 1)
                    onProgress(
                        ((pts / 1000 - from).toFloat() / span.toFloat()).coerceIn(0f, 1f),
                        merger.cues.size + merger.pending()
                    )
                } else {
                    c.releaseOutputBuffer(outIdx, false)
                }
                if (eos || pts > toUs) outputDone = true
            } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (inputDone) {
                    stall++
                    if (stall > 400) outputDone = true
                } else if (merger.samples == 0 && fed > 400) {
                    throw FastUnavailable("decoder gave no output")
                }
            }
        }
        onProgress(1f, merger.cues.size + merger.pending())
    } finally {
        try {
            codec?.stop()
        } catch (e: Exception) {
            // ignore
        }
        try {
            codec?.release()
        } catch (e: Exception) {
            // ignore
        }
        extractor.release()
    }
}

// Slow path: one frame at a time (works on any video the system can open).
private suspend fun slowScan(
    context: Context,
    info: VideoInfo,
    area: Area,
    reader: Reader,
    merger: Merger,
    intervalMs: Long,
    resumeMs: Long,
    from: Long,
    to: Long,
    onProgress: (Float, Int) -> Unit
) {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(context, info.uri)
        val span = max(1L, to - from)
        var t = resumeMs
        while (t <= to) {
            currentCoroutineContext().ensureActive()

            val frame = retriever.getFrameAtTime(t * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
            if (frame != null) {
                val crop = cropBitmap(frame, area)
                frame.recycle()
                val text = reader.read(crop)
                crop.recycle()
                merger.add(t, text)
            }
            t += intervalMs
            onProgress(
                ((t - from).toFloat() / span.toFloat()).coerceIn(0f, 1f),
                merger.cues.size + merger.pending()
            )
        }
    } finally {
        retriever.release()
    }
}

suspend fun extractSubtitles(
    context: Context,
    info: VideoInfo,
    area: Area,
    lang: String,
    intervalMs: Long,
    startMs: Long,
    endMs: Long,
    onProgress: (Float, Int) -> Unit
): List<Cue> {
    val script = LANGS.firstOrNull { it.name == lang }?.script ?: 0
    val recognizer = makeRecognizer(script)
    val reader = Reader(recognizer)

    val from = startMs.coerceIn(0L, info.durationMs)
    val to = endMs.coerceIn(from, info.durationMs)
    val merger = Merger(from)

    try {
        var fastOk = false
        try {
            fastScan(context, info, area, reader, merger, intervalMs, from, to, onProgress)
            fastOk = merger.samples > 0
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fastOk = false
        }

        if (!fastOk) {
            val resume = if (merger.samples > 0) merger.lastT + intervalMs else from
            slowScan(context, info, area, reader, merger, intervalMs, resume, from, to, onProgress)
        }
        return merger.finish(to, intervalMs)
    } finally {
        recognizer.close()
    }
}

fun srtTime(ms: Long): String {
    val h = ms / 3600000
    val m = (ms % 3600000) / 60000
    val s = (ms % 60000) / 1000
    val x = ms % 1000
    return String.format(Locale.US, "%02d:%02d:%02d,%03d", h, m, s, x)
}

fun toSrt(cues: List<Cue>): String {
    val sb = StringBuilder()
    cues.forEachIndexed { i, c ->
        sb.append(i + 1).append('\n')
        sb.append(srtTime(c.startMs)).append(" --> ").append(srtTime(c.endMs)).append('\n')
        sb.append(c.text).append("\n\n")
    }
    return sb.toString()
}

package com.subocr.app

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

data class Cue(val startMs: Long, val endMs: Long, val text: String)

data class Area(val xPct: Float, val yPct: Float, val wPct: Float, val hPct: Float)

private class CueBuilder(val startMs: Long) {
    val votes = HashMap<String, Int>()
    fun add(t: String) {
        votes[t] = (votes[t] ?: 0) + 1
    }
    fun best(): String = votes.maxByOrNull { it.value }?.key ?: ""
}

fun makeRecognizer(lang: String): TextRecognizer = when (lang) {
    "Japanese" -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
    "Chinese" -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    "Korean" -> TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
    "Hindi" -> TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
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
    val retriever = MediaMetadataRetriever()
    val recognizer = makeRecognizer(lang)
    val cues = ArrayList<Cue>()
    try {
        retriever.setDataSource(context, info.uri)

        val aw = area.wPct.coerceIn(1f, 100f)
        val ah = area.hPct.coerceIn(1f, 100f)
        val ax = area.xPct.coerceIn(0f, 100f - aw)
        val ay = area.yPct.coerceIn(0f, 100f - ah)

        val from = startMs.coerceIn(0L, info.durationMs)
        val to = endMs.coerceIn(from, info.durationMs)
        val span = max(1L, to - from)

        var current: CueBuilder? = null
        var curKey = ""
        var prevT = from
        var lastSig: IntArray? = null
        var lastText = ""

        var t = from
        while (t <= to) {
            currentCoroutineContext().ensureActive()

            val frame = retriever.getFrameAtTime(t * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
            if (frame != null) {
                val fw = frame.width
                val fh = frame.height
                val cx = (fw * ax / 100f).toInt().coerceIn(0, fw - 1)
                val cy = (fh * ay / 100f).toInt().coerceIn(0, fh - 1)
                val cw = (fw * aw / 100f).toInt().coerceIn(1, fw - cx)
                val ch = (fh * ah / 100f).toInt().coerceIn(1, fh - cy)
                val crop = Bitmap.createBitmap(frame, cx, cy, cw, ch)

                val sig = signature(crop)
                val ls = lastSig
                val text: String
                if (ls != null && sigDiff(ls, sig) < 3.0) {
                    text = lastText
                } else {
                    val res = recognizer.process(InputImage.fromBitmap(crop, 0)).await()
                    text = clean(res.text)
                    lastSig = sig
                    lastText = text
                }
                crop.recycle()
                frame.recycle()

                val key = norm(text)
                val boundary = (prevT + t) / 2
                val cur = current
                if (key.length < 2) {
                    if (cur != null) {
                        cues.add(Cue(cur.startMs, boundary, cur.best()))
                        current = null
                    }
                } else {
                    if (cur != null && similar(curKey, key)) {
                        cur.add(text)
                        curKey = key
                    } else {
                        if (cur != null) cues.add(Cue(cur.startMs, boundary, cur.best()))
                        val b = CueBuilder(boundary)
                        b.add(text)
                        current = b
                        curKey = key
                    }
                }
                prevT = t
            }

            t += intervalMs
            val pending = if (current != null) 1 else 0
            onProgress(((t - from).toFloat() / span.toFloat()).coerceIn(0f, 1f), cues.size + pending)
        }

        val last = current
        if (last != null) {
            cues.add(Cue(last.startMs, minOf(to, prevT + intervalMs / 2), last.best()))
        }
    } finally {
        retriever.release()
        recognizer.close()
    }

    return cues.map { c ->
        if (c.endMs <= c.startMs) c.copy(endMs = c.startMs + 300) else c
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

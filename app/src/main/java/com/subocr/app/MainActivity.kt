package com.subocr.app

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.max

data class VideoInfo(val uri: Uri, val width: Int, val height: Int, val durationMs: Long)

fun loadInfo(context: Context, uri: Uri): VideoInfo? {
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(context, uri)
        var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return null
        var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return null
        val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        if (rot == 90 || rot == 270) {
            val t = w; w = h; h = t
        }
        val d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        VideoInfo(uri, w, h, d)
    } catch (e: Exception) {
        null
    } finally {
        r.release()
    }
}

fun loadFrame(context: Context, info: VideoInfo, ms: Long): Bitmap? {
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(context, info.uri)
        val dw = 960
        val dh = (dw.toFloat() * info.height / info.width).toInt().coerceAtLeast(1)
        r.getScaledFrameAtTime(ms * 1000, MediaMetadataRetriever.OPTION_CLOSEST, dw, dh)
    } catch (e: Exception) {
        null
    } finally {
        r.release()
    }
}

fun fmt(ms: Long): String {
    val s = ms / 1000
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
    else String.format(Locale.US, "%02d:%02d", m, sec)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) { App() }
            }
        }
    }
}

@Composable
fun App() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val view = LocalView.current

    var info by remember { mutableStateOf<VideoInfo?>(null) }
    var posMs by remember { mutableFloatStateOf(0f) }
    var frame by remember { mutableStateOf<Bitmap?>(null) }

    var xPct by remember { mutableFloatStateOf(5f) }
    var yPct by remember { mutableFloatStateOf(78f) }
    var wPct by remember { mutableFloatStateOf(90f) }
    var hPct by remember { mutableFloatStateOf(20f) }

    val languages = listOf("English", "Japanese", "Chinese", "Korean", "Hindi")
    var lang by remember { mutableStateOf("English") }
    var langMenu by remember { mutableStateOf(false) }
    var intervalMs by remember { mutableLongStateOf(500L) }

    var rangeStartMs by remember { mutableLongStateOf(0L) }
    var rangeEndMs by remember { mutableLongStateOf(0L) }

    var processing by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var foundCount by remember { mutableIntStateOf(0) }
    var cues by remember { mutableStateOf<List<Cue>>(emptyList()) }
    var job by remember { mutableStateOf<Job?>(null) }

    DisposableEffect(processing) {
        view.keepScreenOn = processing
        onDispose { view.keepScreenOn = false }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val i = withContext(Dispatchers.IO) { loadInfo(context, uri) }
                if (i == null) {
                    Toast.makeText(context, "Could not open this video", Toast.LENGTH_SHORT).show()
                } else {
                    info = i
                    frame = null
                    cues = emptyList()
                    rangeStartMs = 0L
                    rangeEndMs = i.durationMs
                    posMs = i.durationMs * 0.1f
                }
            }
        }
    }

    val saver = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.openOutputStream(uri)?.use {
                    it.write(toSrt(cues).toByteArray(Charsets.UTF_8))
                }
                Toast.makeText(context, "SRT saved", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(context, "Save failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    LaunchedEffect(info, posMs) {
        val i = info ?: return@LaunchedEffect
        delay(150)
        val b = withContext(Dispatchers.IO) { loadFrame(context, i, posMs.toLong()) }
        if (b != null) frame = b
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Text("Sub OCR", style = MaterialTheme.typography.headlineSmall)
        Text("Extract hardcoded subtitles to SRT", style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(16.dp))

        Button(
            onClick = { picker.launch(arrayOf("video/*")) },
            enabled = !processing,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (info == null) "Select Video" else "Change Video")
        }

        val i = info
        if (i != null) {
            Spacer(Modifier.height(16.dp))

            val bmp = frame
            if (bmp != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(bmp.width.toFloat() / bmp.height.toFloat())
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.Black)
                ) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize()
                    )
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val xC = xPct.coerceIn(0f, 100f - wPct)
                        val yC = yPct.coerceIn(0f, 100f - hPct)
                        drawRect(
                            color = Color.Yellow,
                            topLeft = Offset(size.width * xC / 100f, size.height * yC / 100f),
                            size = Size(size.width * wPct / 100f, size.height * hPct / 100f),
                            style = Stroke(width = 3.dp.toPx())
                        )
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.Black)
                )
            }

            Spacer(Modifier.height(12.dp))
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("${fmt(posMs.toLong())} / ${fmt(i.durationMs)}")
                    Slider(
                        value = posMs,
                        onValueChange = { posMs = it },
                        valueRange = 0f..max(1f, i.durationMs.toFloat())
                    )
                    Text(
                        "Drag the timeline and stop where the subtitle is easiest to select.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Processing Time Range", style = MaterialTheme.typography.titleMedium)
                    Text("${fmt(rangeStartMs)} – ${fmt(rangeEndMs)}")
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                val p = posMs.toLong()
                                if (p < rangeEndMs) rangeStartMs = p
                                else Toast.makeText(context, "Start must be before end", Toast.LENGTH_SHORT).show()
                            },
                            enabled = !processing,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(0.dp)
                        ) { Text("Set Start") }
                        OutlinedButton(
                            onClick = {
                                val p = posMs.toLong()
                                if (p > rangeStartMs) rangeEndMs = p
                                else Toast.makeText(context, "End must be after start", Toast.LENGTH_SHORT).show()
                            },
                            enabled = !processing,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(0.dp)
                        ) { Text("Set End") }
                        OutlinedButton(
                            onClick = {
                                rangeStartMs = 0L
                                rangeEndMs = i.durationMs
                            },
                            enabled = !processing,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(0.dp)
                        ) { Text("Reset") }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Move the timeline above, then tap Set Start or Set End.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Adjust Subtitle Area", style = MaterialTheme.typography.titleMedium)

                    Text("Width  ${wPct.toInt()}%")
                    Slider(value = wPct, onValueChange = { wPct = it }, valueRange = 10f..100f)

                    Text("Height  ${hPct.toInt()}%")
                    Slider(value = hPct, onValueChange = { hPct = it }, valueRange = 5f..60f)

                    val xMax = max(1f, 100f - wPct)
                    Text("Horizontal Position  ${xPct.coerceIn(0f, xMax).toInt()}%")
                    Slider(
                        value = xPct.coerceIn(0f, xMax),
                        onValueChange = { xPct = it },
                        valueRange = 0f..xMax
                    )

                    val yMax = max(1f, 100f - hPct)
                    Text("Vertical Position  ${yPct.coerceIn(0f, yMax).toInt()}%")
                    Slider(
                        value = yPct.coerceIn(0f, yMax),
                        onValueChange = { yPct = it },
                        valueRange = 0f..yMax
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Video: ${i.width} × ${i.height}, ${fmt(i.durationMs)}")
                    val selW = (i.width * wPct / 100f).toInt()
                    val selH = (i.height * hPct / 100f).toInt()
                    Text("Selection: $selW × $selH")
                    Spacer(Modifier.height(8.dp))
                    Box {
                        OutlinedButton(onClick = { langMenu = true }, enabled = !processing) {
                            Text("Language: $lang")
                        }
                        DropdownMenu(expanded = langMenu, onDismissRequest = { langMenu = false }) {
                            languages.forEach { l ->
                                DropdownMenuItem(
                                    text = { Text(l) },
                                    onClick = { lang = l; langMenu = false }
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("Scan every", style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(1000L to "1 s", 500L to "0.5 s", 250L to "0.25 s").forEach { (v, label) ->
                            if (intervalMs == v) {
                                Button(
                                    onClick = { intervalMs = v },
                                    enabled = !processing,
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(0.dp)
                                ) { Text(label) }
                            } else {
                                OutlinedButton(
                                    onClick = { intervalMs = v },
                                    enabled = !processing,
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(0.dp)
                                ) { Text(label) }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            if (!processing) {
                Button(
                    onClick = {
                        val area = Area(
                            xPct.coerceIn(0f, 100f - wPct),
                            yPct.coerceIn(0f, 100f - hPct),
                            wPct,
                            hPct
                        )
                        val from = rangeStartMs
                        val to = rangeEndMs
                        processing = true
                        progress = 0f
                        foundCount = 0
                        cues = emptyList()
                        job = scope.launch(Dispatchers.Default) {
                            try {
                                val result = extractSubtitles(
                                    context, i, area, lang, intervalMs, from, to
                                ) { p, c ->
                                    progress = p
                                    foundCount = c
                                }
                                cues = result
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(context, "Done: ${result.size} lines", Toast.LENGTH_SHORT).show()
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(context, "Error: ${e.message}", Toast.LENGTH_LONG).show()
                                }
                            } finally {
                                processing = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Process Video") }
            } else {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Text("${(progress * 100).toInt()}%  •  $foundCount lines found")
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { job?.cancel() }, modifier = Modifier.fillMaxWidth()) {
                    Text("Cancel")
                }
            }

            if (!processing && cues.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Found ${cues.size} subtitle lines", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = { saver.launch("subtitles.srt") }, modifier = Modifier.fillMaxWidth()) {
                            Text("Save SRT")
                        }
                        Spacer(Modifier.height(8.dp))
                        cues.take(40).forEach { c ->
                            Text(
                                "${fmt(c.startMs)}  ${c.text.replace("\n", " ")}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Spacer(Modifier.height(4.dp))
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

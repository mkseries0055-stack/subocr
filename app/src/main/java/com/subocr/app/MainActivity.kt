package com.subocr.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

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

fun loadThumbs(context: Context, info: VideoInfo, count: Int): List<Bitmap> {
    val r = MediaMetadataRetriever()
    val out = ArrayList<Bitmap>()
    try {
        r.setDataSource(context, info.uri)
        val dw = 160
        val dh = (dw.toFloat() * info.height / info.width).toInt().coerceAtLeast(1)
        for (k in 0 until count) {
            val t = info.durationMs * k / count + info.durationMs / (2 * count)
            val b = r.getScaledFrameAtTime(t * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, dw, dh)
            if (b != null) out.add(b)
        }
    } catch (e: Exception) {
        // ignore
    } finally {
        r.release()
    }
    return out
}

fun fmt(ms: Long): String {
    val s = ms / 1000
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
    else String.format(Locale.US, "%02d:%02d", m, sec)
}

fun fmtFull(ms: Long): String {
    val h = ms / 3600000
    val m = (ms % 3600000) / 60000
    val s = (ms % 60000) / 1000
    val x = ms % 1000
    return String.format(Locale.US, "%02d:%02d:%02d:%03d", h, m, s, x)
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
fun TrimBar(
    thumbs: List<Bitmap>,
    durationMs: Long,
    startMs: Long,
    endMs: Long,
    posMs: Long,
    enabled: Boolean,
    onStart: (Long) -> Unit,
    onEnd: (Long) -> Unit,
    onSeek: (Long) -> Unit
) {
    val dur = max(1L, durationMs)
    val curStart by rememberUpdatedState(startMs)
    val curEnd by rememberUpdatedState(endMs)
    val onS by rememberUpdatedState(onStart)
    val onE by rememberUpdatedState(onEnd)
    val onK by rememberUpdatedState(onSeek)
    val imgs = remember(thumbs) { thumbs.map { it.asImageBitmap() } }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF1B1B1B))
            .pointerInput(enabled, dur) {
                if (enabled) {
                    detectTapGestures { o ->
                        onK((o.x / size.width * dur).toLong().coerceIn(0L, dur))
                    }
                }
            }
            .pointerInput(enabled, dur) {
                if (enabled) {
                    var target = 2
                    detectDragGestures(
                        onDragStart = { o ->
                            val w = size.width.toFloat()
                            val hw = 14.dp.toPx()
                            val sx = curStart.toFloat() / dur * w + hw / 2
                            val ex = curEnd.toFloat() / dur * w - hw / 2
                            val grab = 32.dp.toPx()
                            target = when {
                                abs(o.x - sx) <= grab && abs(o.x - sx) <= abs(o.x - ex) -> 0
                                abs(o.x - ex) <= grab -> 1
                                else -> 2
                            }
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            val ms = (change.position.x / size.width * dur).toLong().coerceIn(0L, dur)
                            when (target) {
                                0 -> onS(ms)
                                1 -> onE(ms)
                                else -> onK(ms)
                            }
                        }
                    )
                }
            }
    ) {
        Row(Modifier.fillMaxSize()) {
            imgs.forEach { b ->
                Image(
                    bitmap = b,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val sx = startMs.toFloat() / dur * w
            val ex = endMs.toFloat() / dur * w
            val hw = 14.dp.toPx()
            val line = 3.dp.toPx()
            val dim = Color(0xAA000000)
            val blue = Color(0xFF00B0FF)

            drawRect(dim, Offset(0f, 0f), Size(sx, h))
            drawRect(dim, Offset(ex, 0f), Size(max(0f, w - ex), h))
            drawRect(blue, Offset(sx, 0f), Size(max(0f, ex - sx), line))
            drawRect(blue, Offset(sx, h - line), Size(max(0f, ex - sx), line))
            drawRoundRect(blue, Offset(sx, 0f), Size(hw, h), CornerRadius(6.dp.toPx()))
            drawRoundRect(blue, Offset(ex - hw, 0f), Size(hw, h), CornerRadius(6.dp.toPx()))

            val px = posMs.toFloat() / dur * w
            drawLine(Color(0xFFFFC107), Offset(px, 0f), Offset(px, h), strokeWidth = line)
        }
    }
}

@Composable
fun TimeField(
    label: String,
    value: String,
    hint: String,
    maxLen: Int,
    modifier: Modifier,
    onChange: (String) -> Unit
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            value = value,
            onValueChange = { v -> onChange(v.filter { it.isDigit() }.take(maxLen)) },
            placeholder = {
                Text(hint, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            textStyle = LocalTextStyle.current.copy(fontSize = 15.sp, textAlign = TextAlign.Center),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
fun TimeDialog(title: String, currentMs: Long, onDismiss: () -> Unit, onOk: (Long) -> Unit) {
    val ch = (currentMs / 3600000).toInt()
    val cm = ((currentMs % 3600000) / 60000).toInt()
    val cs = ((currentMs % 60000) / 1000).toInt()
    val cx = (currentMs % 1000).toInt()
    var hh by remember { mutableStateOf("") }
    var mm by remember { mutableStateOf("") }
    var ss by remember { mutableStateOf("") }
    var xx by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.fillMaxWidth(0.94f),
        title = { Text(title) },
        text = {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TimeField("hh", hh, String.format(Locale.US, "%02d", ch), 2, Modifier.weight(1f)) { hh = it }
                TimeField("mm", mm, String.format(Locale.US, "%02d", cm), 2, Modifier.weight(1f)) { mm = it }
                TimeField("ss", ss, String.format(Locale.US, "%02d", cs), 2, Modifier.weight(1f)) { ss = it }
                TimeField("msec", xx, String.format(Locale.US, "%03d", cx), 3, Modifier.weight(1f)) { xx = it }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val h = hh.toIntOrNull() ?: ch
                val m = mm.toIntOrNull() ?: cm
                val s = ss.toIntOrNull() ?: cs
                val x = xx.toIntOrNull() ?: cx
                onOk(h * 3600000L + m * 60000L + s * 1000L + x)
            }) { Text("OK") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("CANCEL") } }
    )
}

@Composable
fun EditDialog(
    index: Int,
    cue: Cue,
    onSave: (String) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    var text by remember(cue) { mutableStateOf(cue.text) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit line ${index + 1}") },
        text = {
            Column {
                Text("${fmt(cue.startMs)} → ${fmt(cue.endMs)}", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onDelete) {
                    Text("Delete this line", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(text) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun App() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var info by remember { mutableStateOf<VideoInfo?>(null) }
    var posMs by remember { mutableFloatStateOf(0f) }
    var frame by remember { mutableStateOf<Bitmap?>(null) }
    var thumbs by remember { mutableStateOf<List<Bitmap>>(emptyList()) }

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
    var timeDialog by remember { mutableIntStateOf(0) }

    val processing by ScanState.running.collectAsState()
    val progress by ScanState.progress.collectAsState()
    val foundCount by ScanState.found.collectAsState()
    val cues by ScanState.cues.collectAsState()
    val msg by ScanState.message.collectAsState()

    var editIndex by remember { mutableIntStateOf(-1) }
    var findText by remember { mutableStateOf("") }
    var replaceText by remember { mutableStateOf("") }

    LaunchedEffect(msg) {
        val m = msg
        if (m != null) {
            Toast.makeText(context, m, Toast.LENGTH_SHORT).show()
            ScanState.message.value = null
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (e: Exception) {
                // ignore
            }
            scope.launch {
                val i = withContext(Dispatchers.IO) { loadInfo(context, uri) }
                if (i == null) {
                    Toast.makeText(context, "Could not open this video", Toast.LENGTH_SHORT).show()
                } else {
                    info = i
                    frame = null
                    ScanState.cues.value = emptyList()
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

    val startScan: () -> Unit = start@{
        val i = info ?: return@start
        val intent = Intent(context, ScanService::class.java).apply {
            action = ScanService.ACTION_START
            putExtra("uri", i.uri.toString())
            putExtra("w", i.width)
            putExtra("h", i.height)
            putExtra("dur", i.durationMs)
            putExtra("ax", xPct.coerceIn(0f, 100f - wPct))
            putExtra("ay", yPct.coerceIn(0f, 100f - hPct))
            putExtra("aw", wPct)
            putExtra("ah", hPct)
            putExtra("lang", lang)
            putExtra("interval", intervalMs)
            putExtra("from", rangeStartMs)
            putExtra("to", rangeEndMs)
        }
        context.startForegroundService(intent)
    }

    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        startScan()
    }

    LaunchedEffect(info) {
        thumbs = emptyList()
        val i = info ?: return@LaunchedEffect
        thumbs = withContext(Dispatchers.IO) { loadThumbs(context, i, 8) }
    }

    LaunchedEffect(info, posMs) {
        val i = info ?: return@LaunchedEffect
        delay(150)
        val b = withContext(Dispatchers.IO) { loadFrame(context, i, posMs.toLong()) }
        if (b != null) frame = b
    }

    val idx = editIndex
    if (idx in cues.indices) {
        EditDialog(
            index = idx,
            cue = cues[idx],
            onSave = { newText ->
                ScanState.cues.value = if (newText.isBlank()) {
                    cues.filterIndexed { k, _ -> k != idx }
                } else {
                    cues.toMutableList().also { it[idx] = it[idx].copy(text = newText.trim()) }
                }
                editIndex = -1
            },
            onDelete = {
                ScanState.cues.value = cues.filterIndexed { k, _ -> k != idx }
                editIndex = -1
            },
            onDismiss = { editIndex = -1 }
        )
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
            if (timeDialog == 1) {
                TimeDialog(
                    title = "Select Start Time",
                    currentMs = rangeStartMs,
                    onDismiss = { timeDialog = 0 },
                    onOk = { v ->
                        val t = v.coerceIn(0L, i.durationMs)
                        if (t < rangeEndMs) {
                            rangeStartMs = t
                            posMs = t.toFloat()
                        } else {
                            Toast.makeText(context, "Start must be before end", Toast.LENGTH_SHORT).show()
                        }
                        timeDialog = 0
                    }
                )
            }
            if (timeDialog == 2) {
                TimeDialog(
                    title = "Select End Time",
                    currentMs = rangeEndMs,
                    onDismiss = { timeDialog = 0 },
                    onOk = { v ->
                        val t = v.coerceIn(0L, i.durationMs)
                        if (t > rangeStartMs) {
                            rangeEndMs = t
                            posMs = t.toFloat()
                        } else {
                            Toast.makeText(context, "End must be after start", Toast.LENGTH_SHORT).show()
                        }
                        timeDialog = 0
                    }
                )
            }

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
                    Spacer(Modifier.height(8.dp))

                    TrimBar(
                        thumbs = thumbs,
                        durationMs = i.durationMs,
                        startMs = rangeStartMs,
                        endMs = rangeEndMs,
                        posMs = posMs.toLong(),
                        enabled = !processing,
                        onStart = { ms ->
                            rangeStartMs = ms.coerceIn(0L, max(0L, rangeEndMs - 500L))
                            posMs = rangeStartMs.toFloat()
                        },
                        onEnd = { ms ->
                            rangeEndMs = ms.coerceIn(min(i.durationMs, rangeStartMs + 500L), i.durationMs)
                            posMs = rangeEndMs.toFloat()
                        },
                        onSeek = { ms -> posMs = ms.toFloat() }
                    )

                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { timeDialog = 1 },
                            enabled = !processing,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(0.dp)
                        ) { Text("${fmtFull(rangeStartMs)} ✎", fontSize = 13.sp) }
                        OutlinedButton(
                            onClick = { timeDialog = 2 },
                            enabled = !processing,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(0.dp)
                        ) { Text("${fmtFull(rangeEndMs)} ✎", fontSize = 13.sp) }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "SCAN DURATION  ${fmtFull(rangeEndMs - rangeStartMs)}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center
                    )
                    TextButton(
                        onClick = {
                            rangeStartMs = 0L
                            rangeEndMs = i.durationMs
                        },
                        enabled = !processing
                    ) { Text("Reset full video") }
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

            if (!processing) {
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = {
                        if (Build.VERSION.SDK_INT >= 33 &&
                            ContextCompat.checkSelfPermission(
                                context, Manifest.permission.POST_NOTIFICATIONS
                            ) != PackageManager.PERMISSION_GRANTED
                        ) {
                            notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            startScan()
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Process Video") }
            }
        }

        if (processing) {
            Spacer(Modifier.height(16.dp))
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Scanning in background", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    Text("${(progress * 100).toInt()}%  •  $foundCount lines found")
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "You can leave the app. Progress shows in the notification.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { ScanState.job?.cancel() },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Cancel") }
                }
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

                    Spacer(Modifier.height(12.dp))
                    Text("Find & Replace", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(4.dp))
                    OutlinedTextField(
                        value = findText,
                        onValueChange = { findText = it },
                        label = { Text("Find") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(4.dp))
                    OutlinedTextField(
                        value = replaceText,
                        onValueChange = { replaceText = it },
                        label = { Text("Replace with") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(4.dp))
                    OutlinedButton(
                        onClick = {
                            if (findText.isNotEmpty()) {
                                var changed = 0
                                ScanState.cues.value = cues.map { c ->
                                    if (c.text.contains(findText)) {
                                        changed++
                                        c.copy(text = c.text.replace(findText, replaceText))
                                    } else c
                                }
                                Toast.makeText(context, "Changed $changed lines", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Replace All") }

                    Spacer(Modifier.height(12.dp))
                    Text("Tap a line to edit", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(4.dp))
                    cues.forEachIndexed { n, c ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clickable { editIndex = n }
                                .padding(vertical = 6.dp)
                        ) {
                            Text(
                                "${n + 1}   ${fmt(c.startMs)} → ${fmt(c.endMs)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(c.text, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

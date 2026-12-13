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
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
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

private val LightColors = lightColorScheme(
    primary = Color(0xFF0288D1),
    onPrimary = Color.White,
    background = Color(0xFFF4F7FB),
    onBackground = Color(0xFF101828),
    surface = Color(0xFFF4F7FB),
    onSurface = Color(0xFF101828),
    surfaceVariant = Color(0xFFE3EAF4),
    onSurfaceVariant = Color(0xFF344054),
    outline = Color(0xFF8A94A6),
    error = Color(0xFFD32F2F)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF00B0FF),
    onPrimary = Color(0xFF00212F),
    background = Color(0xFF0B1220),
    onBackground = Color(0xFFE6EDF7),
    surface = Color(0xFF0B1220),
    onSurface = Color(0xFFE6EDF7),
    surfaceVariant = Color(0xFF151D30),
    onSurfaceVariant = Color(0xFFB8C4D9),
    outline = Color(0xFF5B6B88),
    error = Color(0xFFFF6B6B)
)

@Composable
fun HsubTheme(dark: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) DarkColors else LightColors, content = content)
}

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

fun displayName(context: Context, uri: Uri): String {
    try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (i >= 0) {
                    val n = c.getString(i)
                    if (!n.isNullOrBlank()) return n
                }
            }
        }
    } catch (e: Exception) {
        // ignore
    }
    return uri.lastPathSegment ?: "video"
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

fun fmtHms(ms: Long): String {
    val s = ms / 1000
    return String.format(Locale.US, "%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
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
        val prefs = getSharedPreferences("hsub", MODE_PRIVATE)
        setContent {
            var mode by remember { mutableIntStateOf(prefs.getInt("theme", 0)) }
            val dark = when (mode) {
                1 -> false
                2 -> true
                else -> isSystemInDarkTheme()
            }
            HsubTheme(dark) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    App(
                        dark = dark,
                        onTheme = { m ->
                            mode = m
                            prefs.edit().putInt("theme", m).apply()
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun ThemeButton(dark: Boolean, onToggle: () -> Unit, onPick: (Int) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .pointerInput(dark) {
                    detectTapGestures(
                        onTap = { onToggle() },
                        onLongPress = { menu = true }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Text(if (dark) "☀️" else "🌙", fontSize = 18.sp)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("☀️  Light") }, onClick = { onPick(1); menu = false })
            DropdownMenuItem(text = { Text("🌙  Dark") }, onClick = { onPick(2); menu = false })
            DropdownMenuItem(text = { Text("🌓  Auto") }, onClick = { onPick(0); menu = false })
        }
    }
}

@Composable
fun MiniBox(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fontSize: TextUnit = 12.sp,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .height(34.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            fontSize = fontSize,
            maxLines = 1,
            color = if (enabled) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)
        )
    }
}

@Composable
fun MiniSlider(
    value: Float,
    minV: Float,
    maxV: Float,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    trackColorOverride: Color = Color.Unspecified,
    onChange: (Float) -> Unit
) {
    val onC by rememberUpdatedState(onChange)
    val hi = if (maxV > minV) maxV else minV + 1f
    val primary = MaterialTheme.colorScheme.primary
    val trackColor = if (trackColorOverride != Color.Unspecified) trackColorOverride
    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(22.dp)
            .pointerInput(minV, hi, enabled) {
                if (enabled) {
                    detectTapGestures { o ->
                        val r = 8.dp.toPx()
                        val f = ((o.x - r) / max(1f, size.width - 2 * r)).coerceIn(0f, 1f)
                        onC(minV + f * (hi - minV))
                    }
                }
            }
            .pointerInput(minV, hi, enabled) {
                if (enabled) {
                    detectDragGestures { change, _ ->
                        change.consume()
                        val r = 8.dp.toPx()
                        val f = ((change.position.x - r) / max(1f, size.width - 2 * r)).coerceIn(0f, 1f)
                        onC(minV + f * (hi - minV))
                    }
                }
            }
    ) {
        val r = 8.dp.toPx()
        val cy = size.height / 2f
        val x0 = r
        val x1 = max(r + 1f, size.width - r)
        val frac = ((value - minV) / (hi - minV)).coerceIn(0f, 1f)
        val tx = x0 + (x1 - x0) * frac
        val th = 3.dp.toPx()
        drawRoundRect(trackColor, Offset(x0, cy - th / 2f), Size(x1 - x0, th), CornerRadius(th / 2f))
        drawRoundRect(primary, Offset(x0, cy - th / 2f), Size(tx - x0, th), CornerRadius(th / 2f))
        drawCircle(
            if (enabled) primary else trackColor,
            radius = r - 1.dp.toPx(),
            center = Offset(tx, cy)
        )
    }
}

@Composable
fun LabeledSlider(
    label: String,
    value: Float,
    minV: Float,
    maxV: Float,
    modifier: Modifier,
    enabled: Boolean,
    onChange: (Float) -> Unit
) {
    Column(modifier) {
        Text(
            "$label  ${value.toInt()}%",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        MiniSlider(value, minV, maxV, Modifier, enabled) { onChange(it) }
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
            .height(50.dp)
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
fun App(dark: Boolean, onTheme: (Int) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var info by remember { mutableStateOf<VideoInfo?>(null) }
    var fileName by remember { mutableStateOf("") }
    var posMs by remember { mutableFloatStateOf(0f) }
    var frame by remember { mutableStateOf<Bitmap?>(null) }
    var thumbs by remember { mutableStateOf<List<Bitmap>>(emptyList()) }

    var xPct by remember { mutableFloatStateOf(5f) }
    var yPct by remember { mutableFloatStateOf(78f) }
    var wPct by remember { mutableFloatStateOf(90f) }
    var hPct by remember { mutableFloatStateOf(20f) }

    val languages = LANGS.map { it.name }
    var lang by remember { mutableStateOf("English") }
    var langMenu by remember { mutableStateOf(false) }
    var intervalMs by remember { mutableLongStateOf(500L) }
    var intMenu by remember { mutableStateOf(false) }

    var rangeStartMs by remember { mutableLongStateOf(0L) }
    var rangeEndMs by remember { mutableLongStateOf(0L) }
    var timeDialog by remember { mutableIntStateOf(0) }

    var showControls by remember { mutableStateOf(true) }
    var touchStamp by remember { mutableIntStateOf(0) }
    val poke: () -> Unit = {
        showControls = true
        touchStamp++
    }
    val ctrlAlpha by animateFloatAsState(if (showControls) 1f else 0f, label = "ctrl")

    LaunchedEffect(showControls, touchStamp) {
        if (showControls) {
            delay(3000)
            showControls = false
        }
    }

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
                val name = withContext(Dispatchers.IO) { displayName(context, uri) }
                if (i == null) {
                    Toast.makeText(context, "Could not open this video", Toast.LENGTH_SHORT).show()
                } else {
                    info = i
                    fileName = name
                    frame = null
                    ScanState.cues.value = emptyList()
                    rangeStartMs = 0L
                    rangeEndMs = i.durationMs
                    posMs = i.durationMs * 0.1f
                    poke()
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

    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(APP_NAME, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text("Extract hardcoded subtitles to SRT", fontSize = 11.sp, color = labelColor)
            }
            ThemeButton(
                dark = dark,
                onToggle = { onTheme(if (dark) 1 else 2) },
                onPick = { m -> onTheme(m) }
            )
        }

        val i = info
        if (i == null) {
            Button(
                onClick = { picker.launch(arrayOf("video/*")) },
                enabled = !processing,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
            ) { Text("Select Video") }
        } else {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    fileName,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                MiniBox("Change", Modifier.width(76.dp), !processing) {
                    picker.launch(arrayOf("video/*"))
                }
            }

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
                            poke()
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
                            poke()
                        } else {
                            Toast.makeText(context, "End must be after start", Toast.LENGTH_SHORT).show()
                        }
                        timeDialog = 0
                    }
                )
            }

            val bmp = frame
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp),
                contentAlignment = Alignment.Center
            ) {
                if (bmp != null) {
                    val ar = bmp.width.toFloat() / bmp.height.toFloat()
                    val w = if (maxWidth / maxHeight > ar) maxHeight * ar else maxWidth
                    val h = w / ar
                    Box(
                        Modifier
                            .size(w, h)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.Black)
                            .pointerInput(Unit) {
                                detectTapGestures { poke() }
                            }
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
                                style = Stroke(width = 2.dp.toPx())
                            )
                        }

                        if (ctrlAlpha > 0.01f) {
                            Column(
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .alpha(ctrlAlpha)
                                    .fillMaxWidth()
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(Color.Transparent, Color(0xCC000000))
                                        )
                                    )
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        fmtHms(posMs.toLong()),
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        fmtHms(i.durationMs),
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                MiniSlider(
                                    posMs,
                                    0f,
                                    i.durationMs.toFloat(),
                                    Modifier.fillMaxWidth(),
                                    true,
                                    Color(0x66FFFFFF)
                                ) {
                                    posMs = it
                                    poke()
                                }
                            }
                        }
                    }
                } else {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.Black)
                    )
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("PROCESSING TIME RANGE", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = labelColor)
                Text(
                    "Reset",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable(enabled = !processing) {
                        rangeStartMs = 0L
                        rangeEndMs = i.durationMs
                    }
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MiniBox("${fmtFull(rangeStartMs)} ✎", Modifier.weight(1.2f), !processing, 11.sp) {
                    timeDialog = 1
                }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("SCAN DURATION", fontSize = 8.sp, maxLines = 1, color = labelColor)
                    Text(
                        fmtFull(rangeEndMs - rangeStartMs),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
                MiniBox("${fmtFull(rangeEndMs)} ✎", Modifier.weight(1.2f), !processing, 11.sp) {
                    timeDialog = 2
                }
            }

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
                    poke()
                },
                onEnd = { ms ->
                    rangeEndMs = ms.coerceIn(min(i.durationMs, rangeStartMs + 500L), i.durationMs)
                    posMs = rangeEndMs.toFloat()
                    poke()
                },
                onSeek = { ms ->
                    posMs = ms.toFloat()
                    poke()
                }
            )

            Text("SUBTITLE AREA", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = labelColor)
            val xMax = max(1f, 100f - wPct)
            val yMax = max(1f, 100f - hPct)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LabeledSlider("Width", wPct, 10f, 100f, Modifier.weight(1f), !processing) { wPct = it }
                LabeledSlider("Height", hPct, 5f, 60f, Modifier.weight(1f), !processing) { hPct = it }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LabeledSlider(
                    "H. Position", xPct.coerceIn(0f, xMax), 0f, xMax,
                    Modifier.weight(1f), !processing
                ) { xPct = it }
                LabeledSlider(
                    "V. Position", yPct.coerceIn(0f, yMax), 0f, yMax,
                    Modifier.weight(1f), !processing
                ) { yPct = it }
            }
            Text(
                "Video ${i.width}×${i.height}  •  Selection ${(i.width * wPct / 100f).toInt()}×${(i.height * hPct / 100f).toInt()}",
                fontSize = 10.sp,
                color = labelColor
            )

            val intervalLabel = when (intervalMs) {
                1000L -> "1 s"
                250L -> "0.25 s"
                else -> "0.5 s"
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("LANGUAGE", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = labelColor)
                    Box {
                        MiniBox("$lang  ▾", Modifier.fillMaxWidth(), !processing) { langMenu = true }
                        DropdownMenu(expanded = langMenu, onDismissRequest = { langMenu = false }) {
                            languages.forEach { l ->
                                DropdownMenuItem(
                                    text = { Text(l) },
                                    onClick = { lang = l; langMenu = false }
                                )
                            }
                        }
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text("SCAN EVERY", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = labelColor)
                    Box {
                        MiniBox("$intervalLabel  ▾", Modifier.fillMaxWidth(), !processing) { intMenu = true }
                        DropdownMenu(expanded = intMenu, onDismissRequest = { intMenu = false }) {
                            listOf(1000L to "1 s", 500L to "0.5 s", 250L to "0.25 s").forEach { (v, label) ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    onClick = { intervalMs = v; intMenu = false }
                                )
                            }
                        }
                    }
                }
            }

            if (!processing) {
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                ) { Text("Process Video") }
            }
        }

        if (processing) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("Scanning in background", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(6.dp))
                    Text("${(progress * 100).toInt()}%  •  $foundCount lines found", fontSize = 12.sp)
                    Text(
                        "You can leave the app. Progress shows in the notification.",
                        fontSize = 11.sp
                    )
                    Spacer(Modifier.height(6.dp))
                    MiniBox("Cancel", Modifier.fillMaxWidth()) { ScanState.job?.cancel() }
                }
            }
        }

        if (!processing && cues.isNotEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("Found ${cues.size} subtitle lines", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = {
                            val base = fileName.substringBeforeLast('.', fileName).ifBlank { "subtitles" }
                            saver.launch("$base.srt")
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(42.dp)
                    ) { Text("Save SRT") }

                    Spacer(Modifier.height(10.dp))
                    Text("FIND & REPLACE", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = labelColor)
                    Spacer(Modifier.height(4.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = findText,
                            onValueChange = { findText = it },
                            label = { Text("Find") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = replaceText,
                            onValueChange = { replaceText = it },
                            label = { Text("Replace") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    MiniBox("Replace All", Modifier.fillMaxWidth()) {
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
                    }

                    Spacer(Modifier.height(10.dp))
                    Text("Tap a line to edit", fontSize = 11.sp, color = labelColor)
                    Spacer(Modifier.height(4.dp))
                    cues.forEachIndexed { n, c ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clickable { editIndex = n }
                                .padding(vertical = 5.dp)
                        ) {
                            Text(
                                "${n + 1}   ${fmt(c.startMs)} → ${fmt(c.endMs)}",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(c.text, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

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
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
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

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val i = withContext(Dispatchers.IO) { loadInfo(context, uri) }
                if (i == null) {
                    Toast.makeText(context, "Could not open this video", Toast.LENGTH_SHORT).show()
                } else {
                    info = i
                    frame = null
                    posMs = i.durationMs * 0.1f
                }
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

        Button(onClick = { picker.launch(arrayOf("video/*")) }, modifier = Modifier.fillMaxWidth()) {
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
                        OutlinedButton(onClick = { langMenu = true }) { Text("Language: $lang") }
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
            }

            Spacer(Modifier.height(16.dp))
            Button(
                onClick = {
                    Toast.makeText(context, "OCR engine comes in step 2", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Process Video") }
            Spacer(Modifier.height(24.dp))
        }
    }
}

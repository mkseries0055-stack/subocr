package com.subocr.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

object ScanState {
    val running = MutableStateFlow(false)
    val progress = MutableStateFlow(0f)
    val found = MutableStateFlow(0)
    val cues = MutableStateFlow<List<Cue>>(emptyList())
    val message = MutableStateFlow<String?>(null)

    @Volatile
    var job: Job? = null
}

class ScanService : Service() {

    companion object {
        const val ACTION_START = "com.subocr.app.START"
        const val ACTION_CANCEL = "com.subocr.app.CANCEL"
        private const val CHANNEL_ID = "scan"
        private const val NOTIF_ID = 1
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var lastPct = -1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            ScanState.job?.cancel()
            if (!ScanState.running.value) stopSelf()
            return START_NOT_STICKY
        }

        createChannel()
        val first = buildNotification(0, 0)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, first)
        }

        if (intent == null) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (ScanState.running.value) return START_NOT_STICKY

        val uriStr = intent.getStringExtra("uri")
        if (uriStr == null) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val info = VideoInfo(
            Uri.parse(uriStr),
            intent.getIntExtra("w", 1),
            intent.getIntExtra("h", 1),
            intent.getLongExtra("dur", 0L)
        )
        val area = Area(
            intent.getFloatExtra("ax", 0f),
            intent.getFloatExtra("ay", 0f),
            intent.getFloatExtra("aw", 100f),
            intent.getFloatExtra("ah", 20f)
        )
        val lang = intent.getStringExtra("lang") ?: "English"
        val interval = intent.getLongExtra("interval", 500L)
        val from = intent.getLongExtra("from", 0L)
        val to = intent.getLongExtra("to", info.durationMs)

        ScanState.cues.value = emptyList()
        ScanState.progress.value = 0f
        ScanState.found.value = 0
        ScanState.running.value = true
        lastPct = -1

        val nm = getSystemService(NotificationManager::class.java)

        ScanState.job = scope.launch {
            var doneText: String? = null
            try {
                val result = extractSubtitles(
                    applicationContext, info, area, lang, interval, from, to
                ) { p, c ->
                    ScanState.progress.value = p
                    ScanState.found.value = c
                    val pct = (p * 100).toInt()
                    if (pct != lastPct) {
                        lastPct = pct
                        nm.notify(NOTIF_ID, buildNotification(pct, c))
                    }
                }
                ScanState.cues.value = result
                doneText = "Done: ${result.size} lines. Tap to open."
                ScanState.message.value = "Done: ${result.size} lines"
            } catch (e: CancellationException) {
                ScanState.message.value = "Cancelled"
            } catch (e: Exception) {
                ScanState.message.value = "Error: ${e.message}"
                doneText = "Error: ${e.message}"
            } finally {
                ScanState.running.value = false
                stopForeground(STOP_FOREGROUND_REMOVE)
                if (doneText != null) notifyDone(doneText)
                stopSelf()
            }
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Subtitle scanning", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun openAppIntent(): PendingIntent {
        val i = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE)
    }

    private fun buildNotification(pct: Int, found: Int): Notification {
        val cancelIntent = PendingIntent.getService(
            this, 1,
            Intent(this, ScanService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE
        )
        val cancelAction = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
            "Cancel",
            cancelIntent
        ).build()

        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Sub OCR - scanning")
            .setContentText("$pct%  •  $found lines")
            .setProgress(100, pct, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent())
            .addAction(cancelAction)
            .build()
    }

    private fun notifyDone(text: String) {
        val n = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Sub OCR")
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID + 1, n)
    }
}

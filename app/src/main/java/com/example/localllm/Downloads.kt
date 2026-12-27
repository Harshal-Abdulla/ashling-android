package com.example.localllm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

sealed interface DownloadState {
    data class Running(val percent: Int) : DownloadState
    data class Failed(val reason: String) : DownloadState
}

/**
 * Every download in progress, for the whole app.
 *
 * These used to belong to the model screen, so pressing Back, or just rotating
 * the phone, silently threw the download away. Here they outlive any screen.
 */
object Downloads {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()

    private val _states = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    val states: StateFlow<Map<String, DownloadState>> = _states

    fun isRunning(model: ModelInfo) = _states.value[model.fileName] is DownloadState.Running

    fun start(context: Context, model: ModelInfo) {
        if (isRunning(model)) return
        val app = context.applicationContext
        val files = ModelFiles(app)
        val previous = jobs[model.fileName]
        set(model, DownloadState.Running(0))

        jobs[model.fileName] = scope.launch {
            // If this was cancelled a moment ago, let that finish first so the
            // two are not writing to the same file.
            previous?.join()
            try {
                val downloader = ModelDownloader(
                    // A StateFlow ignores a value equal to the last one, so this
                    // only reaches the screen when the percentage changes.
                    onProgress = { done, total ->
                        if (total > 0 && isActive) set(model, DownloadState.Running((done * 100 / total).toInt()))
                    },
                    stillWanted = { isActive }
                )
                val target = files.file(model.fileName)
                if (model.directUrl != null) downloader.direct(model.directUrl, target)
                else downloader.kaggle(model.kagglePath!!, files.kaggleUser, files.kaggleKey, target)

                // First model on this phone: start using it. Otherwise leave the
                // choice alone, somebody may be in the middle of a chat.
                if (!files.file(files.active).isFile) files.active = model.fileName
                set(model, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val reason = when (e) {
                    is java.net.UnknownHostException -> "No internet connection."
                    // The system's own wording is "Software caused connection abort".
                    is java.net.SocketException, is java.net.SocketTimeoutException,
                    is java.net.ProtocolException, is javax.net.ssl.SSLException -> "The connection dropped."
                    else -> if (e.message?.contains("ENOSPC") == true) "The phone ran out of storage."
                    else e.message ?: "Something went wrong."
                }
                set(model, DownloadState.Failed(reason))
            }
        }
        ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java))
    }

    /** Stops the download but keeps what has arrived, to carry on from later. */
    fun pause(model: ModelInfo) {
        jobs[model.fileName]?.cancel()
        set(model, null)
    }

    /** Throws away a half finished download. */
    suspend fun discard(context: Context, model: ModelInfo) {
        // One that was paused a moment ago may still be writing its last piece.
        jobs[model.fileName]?.join()
        if (!isRunning(model)) {
            ModelFiles(context.applicationContext).discardPartial(model)
            set(model, null)
        }
    }

    /** Stops everything but keeps the partial files, so they can be resumed. */
    fun pauseAll(reason: String) {
        _states.value.filterValues { it is DownloadState.Running }.keys.forEach { name ->
            jobs[name]?.cancel()
            _states.update { it + (name to DownloadState.Failed(reason)) }
        }
    }

    private fun set(model: ModelInfo, state: DownloadState?) = _states.update {
        if (state == null) it - model.fileName else it + (model.fileName to state)
    }
}

/**
 * Keeps the app alive while something is downloading.
 *
 * Android is free to kill an app you are not looking at, and a model takes
 * several minutes. A foreground service, the kind with a notification, is how an
 * app says it is still busy. The downloading itself happens in [Downloads].
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wakeLock: PowerManager.WakeLock? = null
    private var watching = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Model downloads", NotificationManager.IMPORTANCE_LOW)
        )
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, ID, notification(Downloads.states.value), type)

        if (!watching) {
            watching = true
            // Stops the processor sleeping when the screen goes off. The limit is
            // a backstop so a bug here can never drain the battery overnight.
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ashling:download")
                .apply { acquire(3 * 60 * 60 * 1000L) }
            scope.launch {
                Downloads.states.collect { states ->
                    if (states.values.any { it is DownloadState.Running }) {
                        manager.notify(ID, notification(states))
                    } else {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(states: Map<String, DownloadState>): Notification {
        val running = states.mapNotNull { (name, s) -> (s as? DownloadState.Running)?.let { name to it.percent } }
        val percent = if (running.isEmpty()) 0 else running.sumOf { it.second } / running.size
        val title = if (running.size == 1) {
            "Downloading ${ModelLibrary.find(running[0].first)?.displayName ?: "model"}"
        } else "Downloading ${running.size} models"
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, ModelLibraryActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(title)
            .setContentText("$percent%")
            .setProgress(100, percent, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .build()
    }

    /** Android 15 only allows this kind of service six hours a day. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Downloads.pauseAll("Android paused this. Tap to carry on.")
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private companion object {
        const val CHANNEL = "downloads"
        const val ID = 1
    }
}

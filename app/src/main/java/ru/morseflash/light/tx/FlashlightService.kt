package ru.morseflash.light.tx

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import ru.morseflash.light.R
import ru.morseflash.light.core.FlashlightController

/**
 * Foreground-сервис: отправляет текст вспышкой, пока приложение свёрнуто/экран выключен.
 */
class FlashlightService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var torch: FlashlightController? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var cancelled = false

    private val binder = LocalBinder()

    inner class LocalBinder : Binder() {
        val isSending: Boolean get() = job?.isActive == true
        fun stop() = stopSending()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSending()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val text = intent?.getStringExtra(EXTRA_TEXT).orEmpty()
                val unit = intent?.getLongExtra(EXTRA_UNIT, DEFAULT_UNIT) ?: DEFAULT_UNIT
                if (text.isNotBlank()) startSending(text, unit)
            }
        }
        return START_NOT_STICKY
    }

    private fun startSending(text: String, unitMs: Long) {
        if (job?.isActive == true) stopSending()

        val controller = FlashlightController(this)
        torch = controller
        controller.open()
        // Ждём, пока camera2 откроется (иначе setTorchMode бросит исключение)
        var waited = 0
        while (!controller.isOpen && waited < 1500) {
            Thread.sleep(30)
            waited += 30
        }

        startForegroundNotification(text)
        acquireWakeLock()

        cancelled = false
        val sender = Sender(unitMs)

        job = scope.launch {
            val started = sender.send(text, torch = { on -> controller.setTorch(on) }, cancel = { cancelled })
            Log.i(TAG, "Передача завершена: $started")
            cleanup()
        }
    }

    private fun stopSending() {
        cancelled = true
        job?.cancel()
        job = null
        cleanup()
    }

    private fun cleanup() {
        torch?.close()
        torch = null
        releaseWakeLock()
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_ID)
        try {
            if (android.os.Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE)
            else @Suppress("DEPRECATION") stopForeground(true)
        } catch (_: Exception) {
        }
    }

    private fun startForegroundNotification(text: String) {
        val channelId = "morse_tx"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val ch = NotificationChannel(channelId, getString(R.string.channel_tx), NotificationManager.IMPORTANCE_LOW)
            nm.createNotificationChannel(ch)
        }
        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle(getString(R.string.tx_running))
            .setContentText(text.take(40))
            .setSmallIcon(android.R.drawable.ic_menu_send)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        val type = if (android.os.Build.VERSION.SDK_INT >= 34)
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        try {
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, notification, type)
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (e: Exception) {
            Log.w(TAG, "startForeground failed", e)
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MorseFlash::tx")
        wakeLock?.acquire(10 * 60 * 1000L)
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    override fun onDestroy() {
        stopSending()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "FlashlightService"
        const val NOTIF_ID = 1001
        const val ACTION_STOP = "ru.morseflash.light.action.STOP"
        const val EXTRA_TEXT = "text"
        const val EXTRA_UNIT = "unit"
        const val DEFAULT_UNIT = 200L

        fun start(context: Context, text: String, unitMs: Long) {
            val i = Intent(context, FlashlightService::class.java)
                .setAction("ru.morseflash.light.action.START")
                .putExtra(EXTRA_TEXT, text)
                .putExtra(EXTRA_UNIT, unitMs)
            androidx.core.content.ContextCompat.startForegroundService(context, i)
        }

        fun stop(context: Context) {
            val i = Intent(context, FlashlightService::class.java).setAction(ACTION_STOP)
            try {
                androidx.core.content.ContextCompat.startForegroundService(context, i)
            } catch (e: Exception) {
                context.stopService(i)
            }
        }
    }
}

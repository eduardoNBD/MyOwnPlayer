package com.myownplayer.app.share

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.PowerManager
import com.myownplayer.app.App
import com.myownplayer.app.MainActivity
import com.myownplayer.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

/** Existe solo mientras hay una transferencia: evita que Android la congele y permite cancelarla desde la notificación. */
class TransferService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val share get() = (application as App).graph.share
    private var watcher: Job? = null
    private var lastId = 0
    private lateinit var wake: PowerManager.WakeLock

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Transferencias", NotificationManager.IMPORTANCE_LOW))
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MyOwnPlayer:envio")
        wake.setReferenceCounted(false)
        wake.acquire(3 * 60 * 60_000L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastId = startId
        if (intent?.action == CANCEL) share.stop()
        // Android exige mostrar la notificación siempre, aunque ya se haya cancelado.
        startForeground(ID, notification(share.state.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        watcher?.cancel()
        watcher = scope.launch {
            // Al aceptar, el estado sigue un instante en «Confirm» antes de empezar a recibir.
            share.state.takeWhile { it.transferring || it is ShareState.Confirm }.collect {
                getSystemService(NotificationManager::class.java).notify(ID, notification(it))
                delay(500)
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            // Con el identificador, un envío iniciado justo ahora no se queda sin servicio.
            stopSelf(lastId)
        }
        return START_NOT_STICKY
    }

    /** La app se quitó de recientes: no debe quedar nada trabajando. */
    override fun onTaskRemoved(rootIntent: Intent?) = share.stop()

    override fun onTimeout(startId: Int, fgsType: Int) {
        share.stop()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        if (wake.isHeld) wake.release()
        super.onDestroy()
    }

    private fun notification(s: ShareState): Notification {
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val cancel = PendingIntent.getService(this, 2, Intent(this, TransferService::class.java).setAction(CANCEL), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (s is ShareState.Progressing) "Transfiriendo ${s.index + 1} de ${s.total}" else "Compartiendo música")
            .setContentText(when (s) { is ShareState.Progressing -> s.name; is ShareState.AwaitingReply -> if (s.check) "Comprueba el código para empezar" else "Esperando que acepten"; is ShareState.Reconnecting -> "Se cortó la conexión, reintentando…"; else -> "Conectando…" })
            .setProgress(100, if (s is ShareState.Progressing) (s.fraction * 100).toInt() else 0, s !is ShareState.Progressing)
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_notification), "Cancelar", cancel).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "transferencias"
        private const val ID = 77
        private const val CANCEL = "cancelar"

        /** Si Android no lo permite, la transferencia sigue igualmente mientras la app esté abierta. */
        fun start(context: Context) { runCatching { context.startForegroundService(Intent(context, TransferService::class.java)) } }
    }
}

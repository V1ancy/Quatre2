package app.quatre.audio

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import app.quatre.R

/**
 * Service de premier plan exigé par Android pour capturer le son des autres apps (MediaProjection).
 * Il obtient la projection et la met à disposition de l'activité via [listener].
 */
class CaptureService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Capture du son", NotificationManager.IMPORTANCE_LOW))
        val notif = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Quatre capte le son du téléphone")
            .setContentText("Change d'entrée dans Quatre pour arrêter")
            .setOngoing(true)
            .build()
        startForeground(1, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        val code = intent?.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data: Intent? = intent?.getParcelableExtra(EXTRA_DATA)
        if (code != Activity.RESULT_OK || data == null) { stopSelf(); return START_NOT_STICKY }

        val mpm = getSystemService(MediaProjectionManager::class.java)
        val mp = try { mpm.getMediaProjection(code, data) } catch (e: Exception) { null }
        if (mp == null) { listener?.invoke(null); stopSelf(); return START_NOT_STICKY }

        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                if (projection === mp) projection = null
                onStopped?.invoke()
                stopSelf()
            }
        }, Handler(Looper.getMainLooper()))
        projection = mp
        listener?.invoke(mp)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        projection?.let { projection = null; it.stop() }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL = "capture"
        @Volatile var projection: MediaProjection? = null
        var listener: ((MediaProjection?) -> Unit)? = null
        var onStopped: (() -> Unit)? = null
    }
}

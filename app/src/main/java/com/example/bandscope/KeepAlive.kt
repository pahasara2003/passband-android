package com.example.bandscope

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.PowerManager

/** Runs while the radio or decoder does, so Android doesn't freeze the app when another one is opened or the screen is off. */
class KeepAlive : Service() {
    private val lock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bandscope:receiving")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("receiving", "Receiving", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        startForeground(
            1,
            Notification.Builder(this, "receiving").setSmallIcon(R.drawable.ic_radio).setContentTitle("Receiving")
                .setContentIntent(open).setOngoing(true).build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
        )
        if (!lock.isHeld) lock.acquire(6 * 3600_000L)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (lock.isHeld) lock.release()
    }

    override fun onBind(intent: Intent?) = null
}

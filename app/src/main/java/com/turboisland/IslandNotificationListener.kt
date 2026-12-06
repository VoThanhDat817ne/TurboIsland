package com.turboisland

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class IslandNotificationListener : NotificationListenerService() {

    companion object {
        @Volatile
        var isConnected = false
            private set

        fun getActiveMediaTitle(ctx: Context): String? {
            if (!isConnected) return null
            return runCatching {
                val msm = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
                val comp = ComponentName(ctx, IslandNotificationListener::class.java)
                val controllers = msm.getActiveSessions(comp)
                val active = controllers.firstOrNull {
                    it.playbackState?.state == PlaybackState.STATE_PLAYING
                } ?: controllers.firstOrNull()
                active?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
            }.getOrNull()
        }

        fun isExternalMediaPlaying(ctx: Context): Boolean {
            if (!isConnected) return false
            return runCatching {
                val msm = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
                val comp = ComponentName(ctx, IslandNotificationListener::class.java)
                msm.getActiveSessions(comp).any {
                    it.playbackState?.state == PlaybackState.STATE_PLAYING
                }
            }.getOrDefault(false)
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        isConnected = true
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        isConnected = false
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || !IslandService.isRunning) return
        if (!Prefs.isFeatureEnabled(this, Prefs.FEAT_ISLAND_NOTIF)) return
        if (sbn.packageName == packageName) return

        val notif = sbn.notification ?: return
        if ((notif.flags and Notification.FLAG_ONGOING_EVENT) != 0) return
        if ((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = notif.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return

        val appLabel = runCatching {
            val ai = packageManager.getApplicationInfo(sbn.packageName, 0)
            packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault("Thông báo")

        IslandBus.onNotificationPosted?.invoke(
            IslandNotifEvent(appLabel, title.ifEmpty { appLabel }, text)
        )
    }
}

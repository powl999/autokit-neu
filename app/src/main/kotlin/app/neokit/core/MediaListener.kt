package app.neokit.core

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.provider.Settings
import android.service.notification.NotificationListenerService

/**
 * Notification access is the only way for a normal app to see other apps' media sessions (title,
 * cover, play/pause). NeoKit does not read or keep any notification content; the service only has
 * to exist and be enabled by the user.
 */
class MediaListener : NotificationListenerService() {
    companion object {
        fun component(ctx: Context) = ComponentName(ctx, MediaListener::class.java)

        fun enabled(ctx: Context): Boolean =
            Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners")?.contains(component(ctx).flattenToString()) == true

        /** The playing session first, else the first active one; null without access. */
        fun activeController(ctx: Context): MediaController? {
            if (!enabled(ctx)) return null
            return runCatching {
                val list = ctx.getSystemService(MediaSessionManager::class.java).getActiveSessions(component(ctx))
                list.firstOrNull { it.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING } ?: list.firstOrNull()
            }.getOrNull()
        }
    }
}

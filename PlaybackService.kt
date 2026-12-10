package com.meuplayer

import android.app.PendingIntent
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

private val FAV = SessionCommand("FAV", Bundle.EMPTY)

/** Deixa os detalhes da notificação em dourado. */
class GoldProvider(private val d: MediaNotification.Provider) : MediaNotification.Provider {
    override fun createNotification(
        mediaSession: MediaSession,
        customLayout: ImmutableList<CommandButton>,
        actionFactory: MediaNotification.ActionFactory,
        onNotificationChangedCallback: MediaNotification.Provider.Callback
    ): MediaNotification {
        val n = d.createNotification(mediaSession, customLayout, actionFactory, onNotificationChangedCallback)
        n.notification.color = 0xFFE3B93C.toInt()
        return n
    }

    override fun handleCustomCommand(session: MediaSession, action: String, extras: Bundle) =
        d.handleCustomCommand(session, action, extras)
}

class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var exo: ExoPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private val saver = object : Runnable {
        override fun run() { save(); handler.postDelayed(this, 3000) }
    }
    private val favListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "favs") updateLayout()
    }
    private val cb = object : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession, controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            val cmds = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().add(FAV).build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(cmds).build()
        }

        override fun onCustomCommand(
            session: MediaSession, controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand, args: Bundle
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction == "FAV") toggleFav()
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    private fun save() {
        val p = exo ?: return
        if (p.mediaItemCount == 0) return
        val q = (0 until p.mediaItemCount).joinToString("\n") { p.getMediaItemAt(it).mediaId }
        getSharedPreferences("player", 0).edit().putString("queue", q)
            .putInt("idx", p.currentMediaItemIndex).putLong("pos", p.currentPosition).apply()
    }

    private fun toggleFav() {
        val id = exo?.currentMediaItem?.mediaId ?: return
        if (id.isEmpty() || id.startsWith("drive:")) return
        val prefs = getSharedPreferences("player", 0)
        val set = HashSet<String>(prefs.getStringSet("favs", emptySet())!!)
        if (!set.add(id)) set.remove(id)
        prefs.edit().putStringSet("favs", set).apply()
        updateLayout()
    }

    private fun updateLayout() {
        val id = exo?.currentMediaItem?.mediaId ?: ""
        val fav = id.isNotEmpty() && !id.startsWith("drive:") &&
            getSharedPreferences("player", 0).getStringSet("favs", emptySet())!!.contains(id)
        val b = CommandButton.Builder()
            .setDisplayName(if (fav) "Desfavoritar" else "Favoritar")
            .setIconResId(if (fav) R.drawable.ic_fav_on else R.drawable.ic_fav_off)
            .setSessionCommand(FAV)
            .build()
        session?.setCustomLayout(ImmutableList.of(b))
    }

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .setUsage(C.USAGE_MEDIA).build(), true
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.repeatMode = Player.REPEAT_MODE_ALL
        exo = player
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = updateLayout()
        })
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        session = MediaSession.Builder(this, player).setCallback(cb).setSessionActivity(open).build()
        val np = DefaultMediaNotificationProvider.Builder(this).build()
        np.setSmallIcon(R.drawable.ic_notif)
        setMediaNotificationProvider(GoldProvider(np))
        getSharedPreferences("player", 0).registerOnSharedPreferenceChangeListener(favListener)
        updateLayout()
        handler.postDelayed(saver, 3000)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        handler.removeCallbacks(saver)
        save()
        getSharedPreferences("player", 0).unregisterOnSharedPreferenceChangeListener(favListener)
        session?.run { player.release(); release() }
        session = null
        super.onDestroy()
    }
}

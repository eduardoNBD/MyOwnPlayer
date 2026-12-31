package com.myownplayer.app.playback

import android.app.PendingIntent
import android.content.Intent
import android.media.AudioManager
import android.os.Process
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.ListenableFuture
import com.myownplayer.app.App
import com.myownplayer.app.MainActivity
import com.myownplayer.app.data.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch

fun Track.toMediaItem(): MediaItem = MediaItem.Builder()
    .setMediaId(id.toString())
    .setUri(android.net.Uri.fromFile(file))
    .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(shownArtist).setAlbumTitle(shownAlbum).setIsPlayable(true).setIsBrowsable(false).build())
    .build()

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val graph = (application as App).graph
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        val audioSession = getSystemService(AudioManager::class.java).generateAudioSessionId()
        player.audioSessionId = audioSession
        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) graph.sleepTimer.cancel()
            }
            private var failures = 0
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_READY) failures = 0 }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                // Un archivo dañado o borrado no debe detener la cola.
                // Pero si fallan todos, con «repetir» activado saltaría de uno a otro sin fin.
                if (++failures < player.mediaItemCount && player.hasNextMediaItem()) { player.seekToNextMediaItem(); player.prepare(); player.play() }
            }
        })
        graph.effects.attach(audioSession)
        scope.launch { graph.settings.data.collect { graph.effects.apply(it) } }
        scope.launch { graph.sleepTimer.state.collect { player.pauseAtEndOfMediaItems = it == SleepState.EndOfTrack } }
        graph.sleepTimer.onExpired = { player.pause() }

        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, player).setSessionActivity(open).setCallback(Callback()).build()
    }

    override fun onGetSession(info: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        val graph = (application as App).graph
        graph.sleepTimer.cancel()
        graph.sleepTimer.onExpired = {}
        graph.effects.release()
        scope.cancel()
        session?.run { player.release(); release() }
        session = null
        super.onDestroy()
    }

    private inner class Callback : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
            // El servicio es exportado por exigencia de Android: solo se admite a esta app y al sistema.
            // Se compara el UID porque el nombre de paquete lo declara quien se conecta.
            if (controller.uid == Process.myUid() || controller.isTrusted) super.onConnect(session, controller)
            else MediaSession.ConnectionResult.reject()

        /** Solo se reproducen canciones de la biblioteca, nunca rutas enviadas por otra app. */
        override fun onAddMediaItems(
            session: MediaSession, controller: MediaSession.ControllerInfo, items: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = scope.future { resolve(items.mapNotNull { it.mediaId.toLongOrNull() }) }

        override fun onPlaybackResumption(
            session: MediaSession, controller: MediaSession.ControllerInfo, isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            val s = (application as App).graph.settings.data.first()
            val items = resolve(s.lastQueue)
            if (items.isEmpty()) throw UnsupportedOperationException("No hay cola guardada")
            MediaSession.MediaItemsWithStartPosition(items, s.lastIndex.coerceIn(items.indices), s.lastPositionMs)
        }
    }

    private suspend fun resolve(ids: List<Long>): MutableList<MediaItem> {
        val dao = (application as App).graph.dao
        val byId = if (ids.size > 20) dao.allTracks().associateBy { it.id } else null
        return ids.mapNotNull { if (byId != null) byId[it] else dao.track(it) }.map { it.toMediaItem() }.toMutableList()
    }
}

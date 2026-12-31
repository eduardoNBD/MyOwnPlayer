package com.myownplayer.app.playback

import android.content.ComponentName
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.myownplayer.app.data.Settings
import com.myownplayer.app.data.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class PlayerState(
    val trackId: Long? = null, val playing: Boolean = false, val durationMs: Long = 0,
    val shuffle: Boolean = false, val repeat: Int = Player.REPEAT_MODE_OFF,
    val queue: List<Long> = emptyList(), val index: Int = 0,
)

/** Puente entre la interfaz y el servicio. Se usa siempre desde el hilo principal. */
class PlayerConnection(private val context: Context, private val scope: CoroutineScope, private val settings: DataStore<Settings>) {
    val state = MutableStateFlow(PlayerState())
    private var controller: MediaController? = null
    private val mutex = Mutex()

    val positionMs: Long get() = controller?.currentPosition ?: 0

    private suspend fun connect(): MediaController = mutex.withLock {
        controller?.takeIf { it.isConnected }?.let { return it }
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        MediaController.Builder(context, token).buildAsync().await().also { c ->
            controller = c
            c.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) {
                    publish(c)
                    if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_TIMELINE_CHANGED)) save()
                }
            })
            publish(c)
        }
    }

    private fun with(action: (MediaController) -> Unit) { scope.launch { action(connect()) } }

    private fun publish(c: MediaController) {
        val queue = state.value.queue
        // La cola solo se reconstruye si cambió, para no recorrer listas largas en cada evento.
        val ids = if (queue.size == c.mediaItemCount && queue.indices.all { c.getMediaItemAt(it).mediaId == queue[it].toString() }) queue
        else (0 until c.mediaItemCount).mapNotNull { c.getMediaItemAt(it).mediaId.toLongOrNull() }
        state.value = PlayerState(
            c.currentMediaItem?.mediaId?.toLongOrNull(), c.isPlaying, c.duration.coerceAtLeast(0),
            c.shuffleModeEnabled, c.repeatMode, ids, c.currentMediaItemIndex,
        )
    }

    fun save() {
        val s = state.value
        if (s.queue.isEmpty()) return
        val position = positionMs
        scope.launch { settings.updateData { it.copy(lastQueue = s.queue, lastIndex = s.index, lastPositionMs = position) } }
    }

    /** Al abrir la app deja lista, en pausa, la última cola. */
    fun restore(saved: Settings) = with { c ->
        if (c.mediaItemCount == 0 && saved.lastQueue.isNotEmpty()) {
            c.setMediaItems(saved.lastQueue.map(::item), saved.lastIndex.coerceIn(saved.lastQueue.indices), saved.lastPositionMs)
            c.prepare()
        }
    }

    private fun item(id: Long) = MediaItem.Builder().setMediaId(id.toString()).build()

    fun play(tracks: List<Track>, index: Int, shuffle: Boolean = false) = with { c ->
        if (tracks.isEmpty()) return@with
        c.shuffleModeEnabled = shuffle
        c.setMediaItems(tracks.map { item(it.id) }, if (shuffle) tracks.indices.random() else index, 0)
        c.prepare(); c.play()
    }

    fun playNext(tracks: List<Track>) = with { c -> c.addMediaItems(if (c.mediaItemCount == 0) 0 else c.currentMediaItemIndex + 1, tracks.map { item(it.id) }); c.prepare() }
    fun enqueue(tracks: List<Track>) = with { c -> c.addMediaItems(tracks.map { item(it.id) }); c.prepare() }
    fun removeAt(index: Int) = with { it.removeMediaItem(index) }
    fun jumpTo(index: Int) = with { it.seekToDefaultPosition(index); it.play() }
    fun toggle() = with { if (it.isPlaying) it.pause() else { it.prepare(); it.play() } }
    fun pause() = with { it.pause() }
    fun next() = with { it.seekToNext() }
    fun previous() = with { it.seekToPrevious() }
    fun seekTo(ms: Long) = with { it.seekTo(ms) }
    fun toggleShuffle() = with { it.shuffleModeEnabled = !it.shuffleModeEnabled }
    fun cycleRepeat() = with {
        it.repeatMode = when (it.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }
}

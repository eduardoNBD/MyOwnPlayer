package com.myownplayer.app.playback

import androidx.datastore.core.DataStore
import com.myownplayer.app.data.Settings
import com.myownplayer.app.data.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Une la cola, el motor y la interfaz. Se usa siempre desde el hilo principal. */
class PlayerConnection(
    private val scope: CoroutineScope, private val settings: DataStore<Settings>, effects: AudioEffects, private val sleep: SleepTimer,
    openOut: () -> AudioOut = ::SpeakerOut,
    private val find: suspend (Long) -> Track?,
) {
    val state = MutableStateFlow(PlayerState())
    /** Último problema de reproducción, para mostrarlo una vez. */
    val error = MutableStateFlow<String?>(null)
    private val queue = PlayQueue()
    private val engine = Engine(effects.equalizer, openOut,
        onAdvance = { id -> main(id) { queue.following(true)?.let(queue::moveTo); failures = 0; loaded(); save() } },
        onEnd = { id -> main(id) { ended() } },
        onError = { id, text, device -> main(id) { failed(text, device) } },
    )
    private var playing = false
    private var durationMs = 0L
    private var failures = 0
    /** Cambia con cada canción: las búsquedas que lleguen tarde se descartan. */
    private var generation = 0

    val positionMs: Long get() = engine.positionMs.let { if (durationMs > 0) it.coerceAtMost(durationMs) else it }

    init {
        sleep.onExpired = ::pause
        // «Parar al terminar esta canción» cambia qué viene después.
        scope.launch { sleep.state.collect { if (it == SleepState.EndOfTrack || it == SleepState.Off) prepareNext() } }
    }

    private fun main(id: Int, action: () -> Unit) { scope.launch { if (engine.session == id) action() } }

    private fun publish() {
        state.value = PlayerState(queue.current, playing, durationMs, queue.shuffle, queue.repeat, queue.items, queue.index)
    }

    /** Carga la canción actual de la cola. */
    private fun load(startMs: Long = 0, play: Boolean = true) {
        val g = ++generation
        val id = queue.current
        playing = play && id != null
        if (id == null) { engine.stop(); durationMs = 0; publish(); return }
        scope.launch {
            val t = find(id)
            if (g != generation) return@launch
            if (t == null || !t.file.isFile) { failed(if (t == null) "Esa canción ya no está en la biblioteca" else "No se encontró «${t.title}»", false); return@launch }
            durationMs = t.durationMs
            engine.play(t.file, startMs, !playing)
            publish()
            prepareNext()
        }
        publish()
    }

    /** El motor ya pasó a la siguiente por su cuenta: solo hay que reflejarlo. */
    private fun loaded() {
        val g = ++generation
        val id = queue.current ?: return
        scope.launch { val t = find(id); if (g == generation) { durationMs = t?.durationMs ?: 0; publish(); prepareNext() } }
        publish()
    }

    private fun prepareNext() {
        val g = generation
        val id = if (sleep.state.value == SleepState.EndOfTrack) null else queue.following(true)?.let { queue.items[it] }
        engine.next = null
        if (id != null) scope.launch { val f = find(id)?.file?.takeIf { it.isFile }; if (g == generation && queue.following(true)?.let { queue.items[it] } == id) engine.next = f }
    }

    private fun ended() {
        val stopHere = sleep.state.value == SleepState.EndOfTrack
        val n = queue.following(true)
        if (stopHere) sleep.cancel()
        // Sin siguiente, queda lista para volver a empezar, como en el teléfono.
        if (n != null) queue.moveTo(n)
        load(play = n != null && !stopHere)
        save()
    }

    private fun failed(text: String, device: Boolean) {
        error.value = text
        failures++
        val n = queue.following(false)
        // Si falla el altavoz, o fallan todas, no tiene sentido seguir saltando.
        if (device || n == null || failures >= minOf(queue.items.size, 20)) { generation++; engine.stop(); playing = false; failures = 0; publish(); return }
        queue.moveTo(n)
        load(play = playing)
    }

    fun save() {
        val s = state.value
        if (s.queue.isEmpty()) return
        val position = positionMs
        scope.launch { settings.updateData { it.copy(lastQueue = s.queue, lastIndex = s.index, lastPositionMs = position) } }
    }

    /** Igual que [save], pero termina antes de volver: para cuando se cierra la app. */
    suspend fun saveNow() {
        val s = state.value
        if (s.queue.isEmpty()) return
        val position = positionMs
        settings.updateData { it.copy(lastQueue = s.queue, lastIndex = s.index, lastPositionMs = position) }
    }

    fun restore(saved: Settings) {
        if (queue.items.isNotEmpty() || saved.lastQueue.isEmpty()) return
        queue.set(saved.lastQueue, saved.lastIndex, false)
        load(saved.lastPositionMs, play = false)
    }

    fun play(tracks: List<Track>, index: Int, shuffle: Boolean = false) {
        if (tracks.isEmpty()) return
        failures = 0
        queue.set(tracks.map { it.id }, if (shuffle) tracks.indices.random() else index, shuffle)
        load(); save()
    }

    fun playNext(tracks: List<Track>) = add(tracks, true)
    fun enqueue(tracks: List<Track>) = add(tracks, false)
    private fun add(tracks: List<Track>, next: Boolean) {
        val empty = queue.items.isEmpty()
        queue.add(tracks.map { it.id }, next)
        if (empty) load(play = false) else { publish(); prepareNext() }
        save()
    }

    fun removeAt(index: Int) { if (queue.remove(index)) load(play = playing) else { publish(); prepareNext() }; save() }
    fun jumpTo(index: Int) { queue.moveTo(index); failures = 0; load(); save() }
    fun toggle() { if (playing) pause() else resume() }

    private fun resume() {
        if (queue.current == null) return
        playing = true
        // Tras un fallo el motor quedó parado: se vuelve a cargar.
        if (engine.session == 0) load(state.value.let { positionMs }) else { engine.pause(false); publish() }
    }

    fun pause() { if (!playing) return; playing = false; engine.pause(true); publish(); save() }
    fun next() { queue.following(false)?.let { queue.moveTo(it); failures = 0; load(play = playing); save() } }

    /** Como en el teléfono: pasados 3 segundos vuelve al principio de la misma canción. */
    fun previous() {
        val p = queue.preceding()
        if (positionMs > 3000 || p == null) seekTo(0) else { queue.moveTo(p); load(play = playing); save() }
    }

    fun seekTo(ms: Long) { if (queue.current != null) load(ms.coerceIn(0, maxOf(0, durationMs - 200)), playing) }
    fun toggleShuffle() { queue.shuffle = !queue.shuffle; publish(); prepareNext() }
    fun cycleRepeat() { queue.repeat = RepeatMode.entries[(queue.repeat.ordinal + 1) % 3]; publish(); prepareNext() }
    fun close() = engine.stop()
}

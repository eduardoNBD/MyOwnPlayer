package com.myownplayer.app.playback

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

sealed interface SleepState {
    data object Off : SleepState
    data object EndOfTrack : SleepState
    data class Running(val remainingMs: Long) : SleepState
}

class SleepTimer(private val scope: CoroutineScope) {
    val state = MutableStateFlow<SleepState>(SleepState.Off)
    /** El servicio de reproducción lo asigna para pausar. */
    var onExpired: () -> Unit = {}
    private var job: Job? = null

    fun start(minutes: Int) {
        job?.cancel()
        val end = SystemClock.elapsedRealtime() + minutes * 60_000L
        job = scope.launch {
            while (true) {
                val left = end - SystemClock.elapsedRealtime()
                if (left <= 0) break
                state.value = SleepState.Running(left)
                delay(minOf(left, 1000))
            }
            state.value = SleepState.Off
            onExpired()
        }
    }

    fun endOfTrack() { job?.cancel(); state.value = SleepState.EndOfTrack }
    fun cancel() { job?.cancel(); state.value = SleepState.Off }
}

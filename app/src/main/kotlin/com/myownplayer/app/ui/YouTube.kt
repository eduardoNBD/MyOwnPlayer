package com.myownplayer.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.myownplayer.app.youtube.YouTubeLink
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.PlayerConstants
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.YouTubePlayer
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.listeners.AbstractYouTubePlayerListener
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.views.YouTubePlayerView

/** Reproductor oficial incrustado: el video siempre queda visible y se detiene al salir. */
@Composable
fun YouTubePane(modifier: Modifier = Modifier) {
    val ui = LocalUi.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    Column(modifier.fillMaxSize().padding(16.dp), Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            text, { text = it; error = null }, Modifier.fillMaxWidth(), label = { Text("Enlace de YouTube") }, singleLine = true,
            isError = error != null, supportingText = { error?.let { Text(it) } },
        )
        Button({
            val id = YouTubeLink.videoId(text)
            if (id == null) error = "Ese enlace no es de un video de YouTube" else ui.videoId = id
        }, enabled = text.isNotBlank()) { Text("Ver video") }
        val id = ui.videoId
        if (id == null) Text("También puedes usar «Compartir» en la app de YouTube y elegir MyOwnPlayer.", style = MaterialTheme.typography.bodyMedium)
        else {
            LaunchedEffect(id) { ui.graph.player.pause() }
            var active by remember { mutableStateOf<YouTubePlayer?>(null) }
            LaunchedEffect(id, active) { active?.loadVideo(id, 0f) }
            AndroidView(
                factory = { context ->
                    YouTubePlayerView(context).also { view ->
                        lifecycle.addObserver(view)
                        view.addYouTubePlayerListener(object : AbstractYouTubePlayerListener() {
                            override fun onReady(youTubePlayer: YouTubePlayer) { active = youTubePlayer }
                            override fun onError(youTubePlayer: YouTubePlayer, e: PlayerConstants.PlayerError) {
                                error = if (e == PlayerConstants.PlayerError.VIDEO_NOT_PLAYABLE_IN_EMBEDDED_PLAYER) "Quien publicó el video no permite verlo fuera de YouTube" else "No se pudo reproducir el video"
                            }
                        })
                    }
                },
                onRelease = { lifecycle.removeObserver(it); it.release() },
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
            )
        }
    }
}

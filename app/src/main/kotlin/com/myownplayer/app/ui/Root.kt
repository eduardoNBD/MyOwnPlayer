package com.myownplayer.app.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.myownplayer.app.AppGraph
import com.myownplayer.app.youtube.YouTubeLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

@Composable
fun Root(graph: AppGraph, sharedText: MutableStateFlow<String?>) {
    val nav = rememberNavController()
    val ui = remember(nav) { Ui(graph, nav) }
    if (!observe(ui)) return
    Themed(ui) {
        var access by remember { mutableStateOf(graph.source.hasAccess()) }
        LifecycleResumeEffect(Unit) {
            access = graph.source.hasAccess()
            onPauseOrDispose { graph.player.save() }
        }
        if (!access) { AccessScreen(graph); return@Themed }

        val context = LocalContext.current
        val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
        LaunchedEffect(Unit) {
            graph.rescan()
            withContext(Dispatchers.IO) { graph.share.cleanLeftovers() }
            graph.player.restore(graph.settings.data.first())
            if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val text by sharedText.collectAsStateWithLifecycle()
        LaunchedEffect(text) {
            val id = text?.let(YouTubeLink::videoId)
            sharedText.value = null
            if (id != null) { ui.videoId = id; nav.navigate("youtube") { launchSingleTop = true } }
        }
        CompositionLocalProvider(LocalUi provides ui) {
            Screens(ui, home = { HomeScreen() }) { composable("youtube") { Page("YouTube") { YouTubePane(Modifier.padding(it)) } } }
        }
    }
}

@Composable
private fun AccessScreen(graph: AppGraph) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(32.dp),
        Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Rounded.LibraryMusic, null, tint = MaterialTheme.colorScheme.primary)
        Text("Encuentra tu música", style = MaterialTheme.typography.headlineSmall)
        Text("MyOwnPlayer necesita acceso a los archivos para buscar canciones en todo el teléfono y guardar letras en ellas. Activa el permiso en la siguiente pantalla y vuelve aquí.")
        Button({ context.startActivity(graph.source.accessIntent()) }) { Text("Dar acceso a los archivos") }
    }
}

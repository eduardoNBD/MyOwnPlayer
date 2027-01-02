package com.myownplayer.app

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.key.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import coil3.ImageLoader
import coil3.SingletonImageLoader
import com.myownplayer.app.share.transferring
import com.myownplayer.app.ui.CoverFetcher
import com.myownplayer.app.ui.CoverKeyer
import com.myownplayer.app.ui.DesktopRoot
import com.myownplayer.app.ui.Shortcuts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Dimension
import java.awt.Frame
import java.awt.event.WindowEvent
import java.awt.event.WindowFocusListener
import java.io.File
import javax.swing.JOptionPane
import javax.swing.SwingUtilities
import kotlin.concurrent.thread
import kotlin.system.exitProcess

internal fun imageLoader(context: coil3.PlatformContext, tags: com.myownplayer.app.metadata.TagEditor) =
    ImageLoader.Builder(context).components { add(CoverKeyer()); add(CoverFetcher.Factory(tags)) }
        // Las portadas abiertas viven fuera de la memoria de Java: sin tope ni turnos, recorrer la biblioteca deprisa la llena.
        .memoryCache { coil3.memory.MemoryCache.Builder().maxSizeBytes(64L shl 20).build() }
        .fetcherCoroutineContext(kotlinx.coroutines.Dispatchers.IO.limitedParallelism(3))
        .decoderCoroutineContext(kotlinx.coroutines.Dispatchers.IO.limitedParallelism(2))
        .build()

/** Restaura la ventana si está minimizada y la pone delante. */
private fun Frame.bringForward() {
    extendedState = extendedState and Frame.ICONIFIED.inv()
    isVisible = true
    // Muchos escritorios ignoran a una app que pide ponerse delante, salvo que esté «siempre encima».
    isAlwaysOnTop = true
    toFront()
    requestFocus()
    isAlwaysOnTop = false
}

/**
 * La librería de la base de datos se descomprime en la carpeta temporal al arrancar. Una vez cargada, en Linux
 * ya se puede borrar: así no queda una copia por cada cierre a la fuerza.
 */
private fun deleteUnpackedLibrary() {
    if (Os.current != Os.LINUX) return
    runCatching { File("/proc/self/maps").useLines { l -> l.map { it.substringAfter("  /", "") }.filter { "androidx_sqliteJni" in it && it.endsWith(".tmp") }.toSet() }.forEach { File("/$it").delete() } }
}

/**
 * Termina el programa. En Linux, al salir, la librería gráfica espera un candado que puede tener el hilo de la ventana,
 * ya detenido por la propia salida: el proceso quedaría vivo y sin ventana. Se toma antes, para que nadie más lo tenga.
 * Se sale con halt porque lo que Java ejecuta al salir con exit podría necesitar ese mismo candado.
 */
private fun finish(): Nothing {
    deleteUnpackedLibrary()
    if (Os.current == Os.LINUX) {
        // Si no se consiguiera el candado, tampoco se espera para siempre.
        thread(isDaemon = true) { Thread.sleep(5_000); Runtime.getRuntime().halt(0) }
        if (runCatching { Class.forName("sun.awt.SunToolkit").getMethod("awtLock").invoke(null) }.onFailure { System.err.println("Sin candado gráfico: $it") }.isSuccess) Runtime.getRuntime().halt(0)
    }
    exitProcess(0)
}

/** Con este nombre el escritorio de Linux relaciona la ventana con su icono; Java no ofrece otra forma de ponerlo. */
private fun nameWindow() {
    if (Os.current != Os.LINUX) return
    runCatching {
        val toolkit = java.awt.Toolkit.getDefaultToolkit()
        toolkit.javaClass.getDeclaredField("awtAppClassName").apply { isAccessible = true }.set(toolkit, "MyOwnPlayer")
    }
}

fun main() {
    val instance = when (val r = SingleInstance.claim(Dirs.data)) {
        is SingleInstance.Result.First -> r.instance
        SingleInstance.Result.Shown -> exitProcess(0)
        SingleInstance.Result.Silent -> {
            nameWindow()
            JOptionPane.showMessageDialog(null, "MyOwnPlayer ya está abierto, pero no responde.", "MyOwnPlayer", JOptionPane.INFORMATION_MESSAGE)
            exitProcess(1)
        }
    }
    nameWindow()
    val graph = AppGraph()
    SingletonImageLoader.setSafe { imageLoader(it, graph.tags) }
    // Por defecto Compose saldría por su cuenta, sin pasar por finish().
    application(exitProcessOnExit = false) {
        val shortcuts = remember { Shortcuts() }
        var asking by remember { mutableStateOf(false) }
        fun quit() { instance.closing = true; graph.close(); exitApplication() }
        Window(
            { if (graph.share.state.value.transferring) asking = true else quit() },
            rememberWindowState(size = DpSize(1180.dp, 760.dp), position = WindowPosition(Alignment.Center)),
            title = "MyOwnPlayer", icon = painterResource("icono.png"), onKeyEvent = shortcuts::handle,
        ) {
            LaunchedEffect(Unit) { window.minimumSize = Dimension(780, 520) }
            LaunchedEffect(Unit) { withContext(Dispatchers.IO) { graph.dao.track(0); deleteUnpackedLibrary() } }
            DisposableEffect(Unit) {
                val l = object : WindowFocusListener {
                    override fun windowGainedFocus(e: WindowEvent) = graph.rescanIfStale()
                    override fun windowLostFocus(e: WindowEvent) = Unit
                }
                window.addWindowFocusListener(l)
                instance.show = { SwingUtilities.invokeAndWait { window.bringForward() } }
                onDispose { instance.show = {}; window.removeWindowFocusListener(l) }
            }
            DesktopRoot(graph, shortcuts) {
                if (asking) AlertDialog(
                    { asking = false }, title = { Text("¿Cerrar y cancelar la transferencia?") }, text = { Text("Las canciones que ya terminaron se conservan.") },
                    confirmButton = { TextButton(::quit) { Text("Cerrar") } },
                    dismissButton = { TextButton({ asking = false }) { Text("Continuar") } },
                )
            }
        }
    }
    instance.close()
    finish()
}

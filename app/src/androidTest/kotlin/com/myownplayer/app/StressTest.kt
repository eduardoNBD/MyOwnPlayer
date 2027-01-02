package com.myownplayer.app

import android.content.Intent
import android.os.Environment
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.myownplayer.app.share.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import kotlin.random.Random

/** Usa el gestor real, con su servicio y notificación, y cancela una y otra vez en momentos al azar. */
@RunWith(AndroidJUnit4::class)
class StressTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext.applicationContext as App
    private data class Use(val threads: Int, val sockets: Int, val files: Int, val heapKb: Long)

    private fun use(): Use {
        repeat(3) { Runtime.getRuntime().gc(); Thread.sleep(150) }
        val links = File("/proc/self/fd").listFiles().orEmpty().mapNotNull { runCatching { android.system.Os.readlink(it.path) }.getOrNull() }
        val r = Runtime.getRuntime()
        return Use(File("/proc/self/task").list()!!.size, links.count { it.startsWith("socket:") }, links.size, (r.totalMemory() - r.freeMemory()) / 1024)
    }
    private fun main(block: () -> Unit) = inst.runOnMainSync(block)
    private fun until(ms: Long, ok: () -> Boolean): Boolean { val end = System.currentTimeMillis() + ms; while (!ok()) { if (System.currentTimeMillis() > end) return false; Thread.sleep(5) }; return true }

    @Test fun enviarYCancelarMuchasVeces() {
        val rounds = InstrumentationRegistry.getArguments().getString("rounds")?.toInt() ?: 40
        inst.uiAutomation.executeShellCommand("appops set ${app.packageName} MANAGE_EXTERNAL_STORAGE allow").close()
        until(5000) { Environment.isExternalStorageManager() }
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); Thread.sleep(2500)

        val song = File(app.cacheDir, "estres.wav")
        inst.context.assets.open("audio/a.wav").use { i -> song.outputStream().use { o -> i.copyTo(o); repeat(40) { o.write(ByteArray(1 shl 20)) } } }
        val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "MyOwnPlayer")
        folder.deleteRecursively()
        val sender = app.graph.share
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val receiver = ShareManager(scope, NsdDiscovery(app, scope), app.cacheDir, folder, AndroidAudioCheck::inspect, { _, _ -> "ok" }, KnownFiles(File(app.cacheDir, "vacia.txt")) { emptyList() })
        val rnd = Random(11)
        val cut = HashMap<String, Int>()
        fun round(cancelAfter: Long?) {
            main { receiver.startReceiving("prueba") }
            val port = (receiver.state.value as ShareState.Waiting).address.substringAfterLast(':').toInt()
            main { sender.send(Peer("prueba", InetAddress.getLoopbackAddress(), port), "Ana") { listOf(Outgoing(song, null)) } }
            val start = System.currentTimeMillis()
            var answered = false
            while (cancelAfter == null || System.currentTimeMillis() - start < cancelAfter) {
                if (!answered && receiver.state.value is ShareState.Confirm) { answered = true; main { receiver.answer(true) } }
                if (sender.state.value.let { it is ShareState.Done || it is ShareState.Failed }) break
                if (System.currentTimeMillis() - start > 30_000) fail("La transferencia no terminó: ${sender.state.value}")
                Thread.sleep(3)
            }
            if (cancelAfter == null) return
            cut.merge(sender.state.value::class.simpleName!!, 1, Int::plus)
            val first = if (rnd.nextBoolean()) sender to receiver else receiver to sender
            main { first.first.stop() }
            // El otro extremo debe enterarse solo; nada puede seguir transfiriendo.
            assertTrue("cancela ${if (first.first === sender) "quien envía" else "quien recibe"}; el otro lado siguió: ${first.second.state.value}", until(3000) { !first.second.state.value.transferring && first.second.state.value !is ShareState.Confirm })
            main { first.second.stop() }
            assertEquals(ShareState.Idle, sender.state.value); assertEquals(ShareState.Idle, receiver.state.value)
        }
        repeat(8) { round(rnd.nextLong(0, 900)) }
        Thread.sleep(1500)
        val before = use()
        repeat(rounds) { round(rnd.nextLong(0, 900)) }
        Thread.sleep(2500)
        val after = use()
        Log.i("MOPSTRESS", "cancelaciones=$rounds por etapa=$cut antes=$before después=$after")
        assertTrue("hilos $before $after", after.threads <= before.threads + 8)
        assertTrue("sockets $before $after", after.sockets <= before.sockets + 2)
        assertTrue("archivos $before $after", after.files <= before.files + 8)
        assertTrue("memoria $before $after", after.heapKb < before.heapKb + 8_000)
        assertEquals("cuarentena", 0, File(app.cacheDir, "cuarentena").list()?.size ?: 0)
        assertTrue("sin parciales", folder.list().orEmpty().none { it.startsWith(".") })
        folder.listFiles().orEmpty().forEach { assertEquals("canción completa", song.length(), it.length()) }

        // Tras todo eso, un envío normal aún llega entero.
        round(null)
        assertTrue("${sender.state.value}", (sender.state.value as ShareState.Done).results.single().ok)
        main { sender.stop(); receiver.stop() }
        folder.deleteRecursively(); song.delete(); File(app.cacheDir, "vacia.txt").delete()
    }
}

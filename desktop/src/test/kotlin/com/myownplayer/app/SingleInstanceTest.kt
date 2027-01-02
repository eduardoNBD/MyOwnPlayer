package com.myownplayer.app

import com.myownplayer.app.SingleInstance.Result
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class SingleInstanceTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `la segunda muestra la primera y se va`() {
        val first = (SingleInstance.claim(tmp.root) as Result.First).instance
        val shown = AtomicInteger(); first.show = { shown.incrementAndGet() }
        repeat(5) { assertEquals(Result.Shown, SingleInstance.claim(tmp.root)) }
        assertEquals(5, shown.get())
        first.close()
        (SingleInstance.claim(tmp.root) as Result.First).instance.close()
    }

    @Test fun `de veinte a la vez solo se abre una`() {
        val pool = Executors.newFixedThreadPool(20)
        val all = pool.invokeAll(List(20) { Callable { SingleInstance.claim(tmp.root) } }).map { it.get() }
        pool.shutdown()
        assertEquals(1, all.count { it is Result.First }); assertEquals(19, all.count { it == Result.Shown })
        all.filterIsInstance<Result.First>().forEach { it.instance.close() }
    }

    @Test fun `si la primera se está cerrando, la segunda espera y se abre`() {
        val first = (SingleInstance.claim(tmp.root) as Result.First).instance
        first.closing = true
        val t = kotlin.concurrent.thread { Thread.sleep(5_000); first.close() }
        val second = SingleInstance.claim(tmp.root)
        assertTrue("$second", second is Result.First); t.join()
        (second as Result.First).instance.close()
    }

    @Test fun `si la primera está colgada, la segunda no espera para siempre ni se abre`() {
        val first = (SingleInstance.claim(tmp.root) as Result.First).instance
        first.show = { Thread.sleep(60_000) }
        val t = System.nanoTime()
        assertEquals(Result.Silent, SingleInstance.claim(tmp.root, silenceMs = 1_000))
        assertTrue(System.nanoTime() - t < 10_000_000_000)
        first.close()
    }

    @Test fun `lo que deja un cierre a la fuerza no impide abrir`() {
        java.nio.channels.ServerSocketChannel.open(java.net.StandardProtocolFamily.UNIX).use { it.bind(java.net.UnixDomainSocketAddress.of(File(tmp.root, "abierta.sock").path)) }
        File(tmp.root, "abierta").writeText("")
        val first = (SingleInstance.claim(tmp.root) as Result.First).instance
        assertEquals(Result.Shown, SingleInstance.claim(tmp.root))
        first.close()
        if (Os.current != Os.WINDOWS) assertEquals("rwx------", java.nio.file.attribute.PosixFilePermissions.toString(java.nio.file.Files.getPosixFilePermissions(tmp.root.toPath())))
    }
}

package com.myownplayer.app

import com.myownplayer.app.share.MdnsDiscovery
import com.myownplayer.app.share.Peer
import com.myownplayer.app.share.lanAddresses
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

class DiscoveryTest {
    private fun until(text: String, test: () -> Boolean) { val end = System.nanoTime() + 15_000_000_000; while (!test()) { assertTrue(text, System.nanoTime() < end); Thread.sleep(20) } }

    @Test fun `se encuentran en la red y dejan de verse`() {
        assumeTrue("Sin red local", lanAddresses().isNotEmpty())
        val a = MdnsDiscovery(); val b = MdnsDiscovery()
        val name = "PC ñ de prueba ${System.nanoTime() % 1000}"
        val seen = ConcurrentHashMap<String, Peer>()
        b.start({ seen[it.name] = it }, { seen.remove(it) })
        a.register(name, 41234)
        until("aparece: $seen") { seen[name]?.port == 41234 }
        assertTrue(seen[name]!!.address in lanAddresses())
        a.unregister()
        until("desaparece: $seen") { seen[name] == null }
        // Al volver a abrir la pantalla debe encontrarlo otra vez.
        b.stop(); a.register(name, 41235)
        b.start({ seen[it.name] = it }, { seen.remove(it) })
        until("reaparece: $seen") { seen[name]?.port == 41235 }
        b.stop(); a.unregister()
        // Sin nada que compartir no debe quedar ningún puerto abierto.
        if (Os.current == Os.LINUX) until("puertos cerrados") { listOf("udp", "udp6").none { f -> val mine = java.io.File("/proc/self/fd").listFiles()!!.mapNotNull { runCatching { java.nio.file.Files.readSymbolicLink(it.toPath()).toString() }.getOrNull() }.toSet()
            java.io.File("/proc/net/$f").readLines().drop(1).any { l -> val c = l.trim().split(Regex("\\s+")); c[1].endsWith(":14E9") && "socket:[${c[9]}]" in mine } } }
    }

    @Test fun `dos con el mismo nombre se ven los dos`() {
        assumeTrue("Sin red local", lanAddresses().isNotEmpty())
        val a = MdnsDiscovery(); val b = MdnsDiscovery(); val c = MdnsDiscovery()
        val name = "Tel repetido ${System.nanoTime() % 1000}"
        val seen = ConcurrentHashMap<String, Peer>()
        a.register(name, 41236); Thread.sleep(3000); b.register(name, 41237)
        c.start({ seen[it.name] = it }, { seen.remove(it) })
        until("los dos: $seen") { seen.values.map { it.port }.containsAll(listOf(41236, 41237)) }
        println("se ven como ${seen.keys.filter { it.startsWith(name) }}")
        assertTrue(seen.keys.filter { it.startsWith(name) }.all { it == name || it == "$name (2)" })
        c.stop(); a.unregister(); b.unregister()
    }
}

package com.myownplayer.app.share

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * Sala de espera: las transferencias se atienden de una en una, así que quien se conecta y calla
 * bloquearía a los demás. Solo pasa quien ya ha empezado a saludar.
 */
class Doorman(private val server: ServerSocket, private val silenceMs: Int = 3_000) {
    private class Guest(val socket: Socket, val leaveAt: Long)

    private val guests = ArrayList<Guest>()
    private fun now() = System.nanoTime() / 1_000_000

    /** La siguiente conexión que saluda. Con [waitMs] distinto de cero se rinde pasado ese tiempo. */
    fun next(waitMs: Int, welcome: (InetAddress, Socket) -> Boolean): Socket {
        val limit = now() + waitMs
        while (true) {
            val ready = guests.firstOrNull { runCatching { it.socket.getInputStream().available() >= GREETING }.getOrDefault(false) }
            if (ready != null) {
                guests -= ready
                // Mientras esperaba pudo quedar vetado.
                if (welcome(ready.socket.inetAddress, ready.socket)) return ready.socket
                runCatching { ready.socket.close() }
                continue
            }
            guests.removeAll { g -> (now() > g.leaveAt).also { if (it) runCatching { g.socket.close() } } }
            val left = limit - now()
            if (waitMs != 0 && left <= 0) throw SocketTimeoutException()
            // Sin nadie en la sala no hay que mirar cada poco.
            server.soTimeout = when {
                guests.isNotEmpty() -> 30
                waitMs != 0 -> left.toInt()
                else -> 0
            }
            val s = try { server.accept() } catch (e: SocketTimeoutException) { continue }
            val from = s.inetAddress
            if (!welcome(from, s) || guests.size >= ROOM || guests.count { it.socket.inetAddress == from } >= PER_ADDRESS) runCatching { s.close() }
            else guests += Guest(s, now() + silenceMs)
        }
    }

    fun close() { guests.forEach { runCatching { it.socket.close() } }; guests.clear() }

    private companion object {
        const val GREETING = 4
        const val ROOM = 32
        const val PER_ADDRESS = 4
    }
}

package com.myownplayer.app.share

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Socket
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class PeerCancelled : IOException("El otro dispositivo canceló")

/**
 * Canal cifrado entre dos dispositivos: ECDH P-256 con claves de un solo uso y AES-GCM.
 * Quien envía se compromete con su clave antes de ver la otra, de modo que un intermediario
 * no puede forzar que [code] coincida en ambas pantallas.
 */
class SecureChannel private constructor(
    private val input: DataInputStream, private val output: DataOutputStream,
    private val sendKey: SecretKeySpec, private val receiveKey: SecretKeySpec, val code: String,
    /** Valor secreto y único de esta conexión: ata a ella las pruebas de reanudación. */
    val binding: ByteArray,
) {
    private var sent = 0L
    private var received = 0L

    @Synchronized
    fun send(type: Int, data: ByteArray, count: Int = data.size) {
        val c = Cipher.getInstance(AES).apply { init(Cipher.ENCRYPT_MODE, sendKey, nonce(sent++)) }
        val plain = ByteArray(count + 1)
        plain[0] = type.toByte()
        data.copyInto(plain, 1, 0, count)
        val sealed = c.doFinal(plain)
        output.writeInt(sealed.size)
        output.write(sealed)
        output.flush()
    }

    fun receive(type: Int, maxSize: Int): ByteArray {
        val size = input.readInt()
        if (size < 17 || size > maxSize + 17) throw IOException("Mensaje con tamaño no válido")
        val sealed = ByteArray(size).also(input::readFully)
        val c = Cipher.getInstance(AES).apply { init(Cipher.DECRYPT_MODE, receiveKey, nonce(received++)) }
        val plain = c.doFinal(sealed)
        if (plain[0].toInt() == BYE) throw PeerCancelled()
        if (plain[0].toInt() != type) throw IOException("Mensaje inesperado")
        return plain.copyOfRange(1, plain.size)
    }

    /** Mientras se envían datos el otro lado solo puede hablar para cancelar. */
    fun checkCancelled() {
        if (input.available() > 0) { receive(BYE, 0); throw PeerCancelled() }
    }

    /** Avisa de una cancelación voluntaria, para que el otro lado no espere una reconexión. */
    fun bye() = send(BYE, ByteArray(0))

    /**
     * Espera hasta [waitMs] por si el otro extremo se fue. Solo es válido cuando no debe enviar nada:
     * cualquier byte también cuenta como fallo.
     */
    fun peerGone(socket: Socket, waitMs: Int): Boolean {
        val previous = socket.soTimeout
        socket.soTimeout = waitMs
        return try {
            input.mark(1)
            input.read()
            true
        } catch (e: java.net.SocketTimeoutException) {
            false
        } catch (e: IOException) {
            true
        } finally {
            runCatching { socket.soTimeout = previous }
        }
    }

    private fun nonce(counter: Long) = GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(0).putLong(counter).array())

    companion object {
        private const val AES = "AES/GCM/NoPadding"
        private const val BYE = 9
        private const val MAGIC = 0x4D4F5032 // "MOP2"

        fun open(socket: Socket, sender: Boolean): SecureChannel {
            // Sin esto, cada mensaje corto espera unos 40 ms: con miles de canciones serían minutos.
            socket.tcpNoDelay = true
            val input = DataInputStream(socket.getInputStream().buffered())
            val output = DataOutputStream(socket.getOutputStream().buffered())
            fun write(b: ByteArray) { output.writeInt(b.size); output.write(b); output.flush() }
            fun read(): ByteArray {
                val n = input.readInt()
                if (n !in 1..512) throw IOException("Saludo no válido")
                return ByteArray(n).also(input::readFully)
            }
            output.writeInt(MAGIC); output.flush()
            if (input.readInt() != MAGIC) throw IOException("El otro dispositivo tiene otra versión de MyOwnPlayer. Actualiza ambos")

            val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
            val mine = pair.public.encoded
            val myNonce = ByteArray(32).also(SecureRandom()::nextBytes)
            val theirs: ByteArray
            val theirNonce: ByteArray
            if (sender) {
                write(sha(mine, myNonce))
                theirs = read(); theirNonce = read()
                write(mine); write(myNonce)
            } else {
                val commitment = read()
                write(mine); write(myNonce)
                theirs = read(); theirNonce = read()
                if (!MessageDigest.isEqual(commitment, sha(theirs, theirNonce))) throw IOException("La identidad del otro dispositivo cambió")
            }
            val shared = KeyAgreement.getInstance("ECDH").run {
                init(pair.private)
                doPhase(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(theirs)), true)
                generateSecret()
            }
            val transcript = if (sender) mine + theirs else theirs + mine
            val salt = if (sender) myNonce + theirNonce else theirNonce + myNonce
            val root = mac(salt, shared)
            val toReceiver = SecretKeySpec(mac(root, "envio".toByteArray() + transcript), "AES")
            val toSender = SecretKeySpec(mac(root, "respuesta".toByteArray() + transcript), "AES")
            val number = (ByteBuffer.wrap(mac(root, "codigo".toByteArray() + transcript)).long and Long.MAX_VALUE) % 1_000_000
            val code = number.toString().padStart(6, '0').chunked(3).joinToString(" ")
            return SecureChannel(input, output, if (sender) toReceiver else toSender, if (sender) toSender else toReceiver, code, mac(root, "vinculo".toByteArray() + transcript))
        }

        private fun sha(vararg parts: ByteArray) = MessageDigest.getInstance("SHA-256").run { parts.forEach(::update); digest() }
        fun mac(key: ByteArray, data: ByteArray) = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }
    }
}

package com.myownplayer.app.metadata.tags

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile

/** Ninguna etiqueta legítima ocupa más; impide que un tamaño falso agote la memoria. */
internal const val MAX_TAG = 48 shl 20

internal fun ByteArray.u8(at: Int) = this[at].toInt() and 0xFF
internal fun ByteArray.be16(at: Int) = (u8(at) shl 8) or u8(at + 1)
internal fun ByteArray.be24(at: Int) = (be16(at) shl 8) or u8(at + 2)
internal fun ByteArray.be32(at: Int) = (be16(at).toLong() shl 16) or be16(at + 2).toLong()
internal fun ByteArray.be64(at: Int) = (be32(at) shl 32) or be32(at + 4)
internal fun ByteArray.le16(at: Int) = u8(at) or (u8(at + 1) shl 8)
internal fun ByteArray.le32(at: Int) = le16(at).toLong() or (le16(at + 2).toLong() shl 16)
internal fun ByteArray.le64(at: Int) = le32(at) or (le32(at + 4) shl 32)

internal fun be16(n: Int) = byteArrayOf((n shr 8).toByte(), n.toByte())
internal fun be24(n: Int) = byteArrayOf((n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
internal fun be32(n: Long) = ByteArray(4) { (n shr (24 - 8 * it)).toByte() }
internal fun be64(n: Long) = ByteArray(8) { (n shr (56 - 8 * it)).toByte() }
internal fun le32(n: Long) = ByteArray(4) { (n shr (8 * it)).toByte() }

internal fun ByteArray.has(text: String, at: Int = 0) =
    at >= 0 && size >= at + text.length && text.indices.all { u8(at + it) == text[it].code }

internal fun ByteArray.latin(from: Int = 0, to: Int = size) = String(this, from, to - from, Charsets.ISO_8859_1)
internal fun String.latin() = toByteArray(Charsets.ISO_8859_1)

internal inline fun bytes(write: ByteArrayOutputStream.() -> Unit): ByteArray = ByteArrayOutputStream().apply(write).toByteArray()

/** Lee hasta [count] bytes; menos si el archivo termina antes. */
internal fun RandomAccessFile.at(offset: Long, count: Int): ByteArray {
    val left = length() - offset
    if (offset < 0 || left <= 0 || count <= 0) return ByteArray(0)
    val out = ByteArray(minOf(count.toLong(), left).toInt())
    seek(offset)
    readFully(out)
    return out
}

/** Lee exactamente [count] bytes de una etiqueta. */
internal fun RandomAccessFile.tag(offset: Long, count: Long): ByteArray {
    if (count !in 0..MAX_TAG) throw IOException("La etiqueta es demasiado grande")
    if (offset < 0 || offset + count > length()) throw EOFException("La etiqueta está incompleta")
    return at(offset, count.toInt())
}

internal fun RandomAccessFile.forRange(from: Long, to: Long, use: (ByteArray, Int) -> Unit) {
    val buffer = ByteArray(1 shl 16)
    var at = from
    while (at < to) {
        seek(at)
        val n = read(buffer, 0, minOf(buffer.size.toLong(), to - at).toInt())
        if (n <= 0) throw EOFException("El archivo terminó antes de lo esperado")
        use(buffer, n)
        at += n
    }
}

internal fun RandomAccessFile.copy(from: Long, to: Long, out: OutputStream) = forRange(from, to) { b, n -> out.write(b, 0, n) }

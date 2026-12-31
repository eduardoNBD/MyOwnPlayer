package com.myownplayer.app

import com.myownplayer.app.data.AudioFormat
import com.myownplayer.app.share.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TagsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val mp3 by lazy { javaClass.classLoader!!.getResourceAsStream("audio/a.mp3")!!.readBytes() }
    private fun tag(n: Int, version: Int = 3) = byteArrayOf(0x49, 0x44, 0x33, version.toByte(), 0, 0, 0, 0, (n shr 7).toByte(), (n and 127).toByte()) + ByteArray(n)
    private fun check(b: ByteArray) = AudioSignature.inspect(tmp.newFile().apply { writeBytes(b) }, "a.mp3")

    @Test fun `acepta varias etiquetas seguidas y restos tras ellas`() {
        assertEquals(Inspection.Safe(AudioFormat.MP3), check(tag(4086) + mp3))
        assertEquals(Inspection.Safe(AudioFormat.MP3), check(tag(100) + tag(23, 4) + tag(5) + mp3))
        val audio = mp3.drop(10 + ((mp3[8].toInt() shl 7) or mp3[9].toInt())).toByteArray()
        assertEquals(Inspection.Safe(AudioFormat.MP3), check(tag(50) + byteArrayOf(-1, 0, 0, 0) + ByteArray(500) + audio))
    }

    @Test fun `las etiquetas no sirven para colar otra cosa`() {
        val program = "MZ".toByteArray() + ByteArray(20_000) { (it * 31).toByte() }
        assertTrue(check(tag(100) + tag(23) + program) is Inspection.Blocked)
        assertTrue(check(program.copyOf(300) + mp3) is Inspection.Blocked)
        assertTrue(check(tag(10) + ByteArray(20_000) { -1 }) is Inspection.Blocked)
        assertTrue("etiquetas sin fin", check((1..5000).map { tag(0) }.reduce { a, b -> a + b }) is Inspection.Blocked)
        val random = kotlin.random.Random(7)
        repeat(3000) { assertTrue(check(tag(10) + random.nextBytes(9000)) is Inspection.Blocked) }
    }
}

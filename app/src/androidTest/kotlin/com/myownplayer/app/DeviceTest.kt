package com.myownplayer.app

import android.content.Context
import android.os.Environment
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.myownplayer.app.data.AudioFormat
import com.myownplayer.app.metadata.tags.CoverChange
import com.myownplayer.app.metadata.TagEditor
import com.myownplayer.app.metadata.TagInfo
import com.myownplayer.app.share.AndroidAudioCheck
import com.myownplayer.app.share.Inspection
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class DeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val tags = TagEditor(context)
    private lateinit var dir: File

    @Before fun setUp() {
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("appops set ${context.packageName} MANAGE_EXTERNAL_STORAGE allow").close()
        repeat(50) { if (Environment.isExternalStorageManager()) return@repeat; Thread.sleep(100) }
        dir = File(Environment.getExternalStorageDirectory(), "Music/mop-test").apply { mkdirs() }
    }
    @After fun tearDown() { dir.deleteRecursively() }

    private fun sample(name: String) = File(dir, name).apply {
        InstrumentationRegistry.getInstrumentation().context.assets.open("audio/$name").use { i -> outputStream().use(i::copyTo) }
    }

    @Test fun letraYDatosEnCadaFormato() {
        for (f in AudioFormat.entries) {
            val file = sample("a.${f.extensions.first()}")
            val lyrics = "[00:01.00]Corazón ñandú\n[00:02.00]日本語"
            tags.saveLyrics(file, lyrics)
            assertEquals("$f letra", lyrics, tags.lyrics(file)?.raw?.replace("\r\n", "\n"))
            assertEquals("$f .lrc", f == AudioFormat.AAC, TagEditor.sidecar(file)!!.exists())
            if (f != AudioFormat.AAC) {
                assertEquals("$f título", "Prueba", tags.read(file).title)
                val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(100)
                tags.saveInfo(file, TagInfo("Nuevo", "Año", "Álbum", "Rock", "1999", "7"), CoverChange(png, "image/png"))
                val info = tags.read(file)
                assertEquals("$f", listOf("Nuevo", "Año", "Álbum", "Rock", "1999", "7"), listOf(info.title, info.artist, info.album, info.genre, info.year, info.trackNumber))
                assertArrayEquals("$f portada", png, tags.cover(file))
                assertEquals("$f conserva la letra", lyrics, tags.lyrics(file)?.raw)
            }
            assertTrue("$f duración", tags.read(file).durationMs in 2800..3300)
            assertTrue("$f sigue siendo audio válido", AndroidAudioCheck.inspect(file, file.name) is Inspection.Safe)
            tags.saveLyrics(file, "")
            assertNull("$f sin letra", tags.lyrics(file))
        }
        assertTrue("sin temporales", dir.list()!!.none { it.endsWith("mop-tmp") })
    }

    /** CVE-2023-47466: TagLib anterior a 2.0 se cerraba al escribir en un WAV que solo tiene un bloque id3. */
    @Test fun wavSoloConId3NoCierraLaApp() {
        val file = File(dir, "cve.wav")
        val id3 = "ID3".toByteArray() + byteArrayOf(4, 0, 0, 0, 0, 0, 0)
        fun le(n: Int) = byteArrayOf(n.toByte(), (n shr 8).toByte(), 0, 0)
        for (chunk in listOf("id3 ", "ID3 ")) {
            file.writeBytes("RIFF".toByteArray() + le(4 + 8 + id3.size) + "WAVE".toByteArray() + chunk.toByteArray() + le(id3.size) + id3)
            runCatching { tags.saveLyrics(file, "x") }
            runCatching { tags.saveInfo(file, TagInfo("x"), CoverChange(ByteArray(10))) }
        }
    }

    @Test fun recortaMetadatosGigantes() {
        val file = sample("a.flac")
        tags.saveInfo(file, TagInfo(title = "A".repeat(3_000_000), artist = "a\nb"), null)
        assertEquals(TagEditor.MAX_FIELD, tags.read(file).title.length)
        assertEquals("a b", tags.read(file).artist)
    }

    @Test fun aceptaMp3ConDosEtiquetas() {
        val file = sample("a.mp3")
        val extra = byteArrayOf(0x49, 0x44, 0x33, 3, 0, 0, 0, 0, 31, 118) + ByteArray(4086)
        file.writeBytes(extra + file.readBytes())
        assertEquals(Inspection.Safe(AudioFormat.MP3), AndroidAudioCheck.inspect(file, file.name))
    }

    @Test fun aceptaMusicaConExtensionEquivocada() {
        for (f in AudioFormat.entries) for (wrong in AudioFormat.entries) {
            assertEquals("$f como $wrong", Inspection.Safe(f), AndroidAudioCheck.inspect(sample("a.${f.extensions.first()}"), "tema.${wrong.extensions.first()}"))
        }
        assertTrue(AndroidAudioCheck.inspect(sample("video.mp4"), "tema.mp3") is Inspection.Blocked)
    }

    @Test fun bloqueaVideoDisfrazado() {
        assertTrue(AndroidAudioCheck.inspect(sample("video.mp4"), "cancion.m4a") is Inspection.Blocked)
    }
}

package com.myownplayer.app

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.myownplayer.app.data.AudioFormat
import com.myownplayer.app.metadata.TagEditor
import com.myownplayer.app.share.AndroidAudioCheck
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import kotlin.random.Random

/** Archivos corruptos contra el lector de metadatos y el extractor de Android, que sí es nativo y podría tumbar el proceso. */
@RunWith(AndroidJUnit4::class)
class FuzzTest {
    @Test fun archivosMutados() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val seconds = args.getString("seconds")?.toInt() ?: 15
        val start = args.getString("seed")?.toInt() ?: 1
        val tags = TagEditor(inst.targetContext)
        val samples = AudioFormat.entries.associateWith { f -> inst.context.assets.open("audio/a.${f.extensions.first()}").use { it.readBytes() } }
        val limit = System.currentTimeMillis() + seconds * 1000
        var seed = start
        while (System.currentTimeMillis() < limit) {
            val rnd = Random(seed)
            val format = AudioFormat.entries[seed % AudioFormat.entries.size]
            val bytes = samples.getValue(format).let { if (rnd.nextInt(5) == 0) it.copyOf(rnd.nextInt(1, it.size)) else it.copyOf() }
            // Casi todas las estructuras interesantes están al principio o al final.
            repeat(rnd.nextInt(1, 10)) {
                val zone = minOf(bytes.size, if (rnd.nextBoolean()) 200 else 2000)
                val at = if (rnd.nextInt(4) == 0) bytes.size - 1 - rnd.nextInt(zone) else rnd.nextInt(zone)
                if (rnd.nextInt(3) == 0) for (i in at until minOf(at + 4, bytes.size)) bytes[i] = if (rnd.nextBoolean()) -1 else 0
                else bytes[at] = rnd.nextInt().toByte()
            }
            val file = File(inst.targetContext.cacheDir, "fuzz.${format.extensions.first()}")
            RandomAccessFile(file, "rw").use { it.setLength(0); it.write(bytes) }
            Log.i("MOPFUZZ", "$seed $format")
            val t = System.currentTimeMillis()
            tags.read(file); tags.cover(file); tags.lyrics(file)
            if (seed % 5 == 0) AndroidAudioCheck.inspect(file, file.name)
            if (seed % 7 == 0) runCatching { tags.saveLyrics(file, "x") }
            val took = System.currentTimeMillis() - t
            if (took > 3000) Log.w("MOPFUZZ", "LENTO $seed $format $took ms")
            seed++
        }
        Log.i("MOPFUZZ", "FIN ${seed - start} archivos")
    }
}

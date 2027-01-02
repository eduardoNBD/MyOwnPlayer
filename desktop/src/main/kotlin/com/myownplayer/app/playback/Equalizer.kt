package com.myownplayer.app.playback

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Filtro de segundo orden para dos canales (fórmulas de Robert Bristow-Johnson). */
private class Biquad(private val b0: Double, private val b1: Double, private val b2: Double, private val a1: Double, private val a2: Double) {
    private val z = DoubleArray(4)
    fun run(x: Double, channel: Int): Double {
        val i = channel * 2
        val y = b0 * x + z[i]
        z[i] = b1 * x - a1 * y + z[i + 1]
        z[i + 1] = b2 * x - a2 * y
        return y
    }

    companion object {
        fun peak(hz: Double, db: Double, rate: Int): Biquad {
            val a = 10.0.pow(db / 40); val w = 2 * PI * hz / rate; val alpha = sin(w) / (2 * 1.1); val n = 1 + alpha / a
            return Biquad((1 + alpha * a) / n, -2 * cos(w) / n, (1 - alpha * a) / n, -2 * cos(w) / n, (1 - alpha / a) / n)
        }
        fun lowShelf(hz: Double, db: Double, rate: Int): Biquad {
            val a = 10.0.pow(db / 40); val w = 2 * PI * hz / rate; val c = cos(w); val s = 2 * sqrt(a) * sin(w) / 2 * sqrt(2.0)
            val n = (a + 1) + (a - 1) * c + s
            return Biquad(a * ((a + 1) - (a - 1) * c + s) / n, 2 * a * ((a - 1) - (a + 1) * c) / n, a * ((a + 1) - (a - 1) * c - s) / n,
                -2 * ((a - 1) + (a + 1) * c) / n, ((a + 1) + (a - 1) * c - s) / n)
        }
    }
}

/** Ecualizador, refuerzo de graves y volumen sobre muestras de 16 bits en estéreo. */
class Equalizer(private val rate: Int) {
    private data class Setup(val gains: List<Int>, val bass: Int, val volume: Float)
    @Volatile private var wanted = Setup(emptyList(), 0, 1f)
    private var current: Setup? = null
    private var filters = emptyList<Biquad>()
    private var limiter = 1.0
    private var volume = 1.0

    /** Ganancias en milibelios; lista vacía si está apagado. */
    fun set(gains: List<Int>, bass: Int, volume: Float) { wanted = Setup(gains, bass, volume.coerceIn(0f, 1f)) }

    fun process(b: ByteArray, count: Int) {
        val s = wanted
        if (s.gains != current?.gains || s.bass != current?.bass) {
            filters = s.gains.mapIndexedNotNull { i, g -> if (g == 0 || i >= BANDS.size) null else Biquad.peak(BANDS[i].toDouble(), g / 100.0, rate) } +
                if (s.bass > 0) listOf(Biquad.lowShelf(90.0, s.bass / 100.0, rate)) else emptyList()
        }
        current = s
        // El oído no percibe el volumen en línea recta; al cuadrado, el control resulta natural.
        val target = (s.volume * s.volume).toDouble()
        if (filters.isEmpty() && target == 1.0 && volume == 1.0 && limiter == 1.0) return
        var i = 0
        while (i + 3 < count) {
            var l = ((b[i].toInt() and 0xFF) or (b[i + 1].toInt() shl 8)) / 32768.0
            var r = ((b[i + 2].toInt() and 0xFF) or (b[i + 3].toInt() shl 8)) / 32768.0
            for (f in filters) { l = f.run(l, 0); r = f.run(r, 1) }
            // Al subir bandas el sonido podría saturar: se baja justo lo necesario y se recupera poco a poco.
            val peak = maxOf(abs(l), abs(r))
            limiter = if (peak * limiter > 1) 1 / peak else minOf(1.0, limiter + 0.00002)
            volume += (target - volume) * 0.002
            if (abs(target - volume) < 1e-5) volume = target
            val k = limiter * volume
            put(b, i, l * k); put(b, i + 2, r * k)
            i += 4
        }
    }

    private fun put(b: ByteArray, at: Int, v: Double) {
        val n = (v * 32768).toInt().coerceIn(-32768, 32767)
        b[at] = n.toByte(); b[at + 1] = (n shr 8).toByte()
    }

    companion object { val BANDS = listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000) }
}

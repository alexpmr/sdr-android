package io.github.alexpmr.sdrandroid

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin

internal val CTCSS_TONES = doubleArrayOf(
    67.0, 69.3, 71.9, 74.4, 77.0, 79.7, 82.5, 85.4, 88.5, 91.5, 94.8, 97.4, 100.0,
    103.5, 107.2, 110.9, 114.8, 118.8, 123.0, 127.3, 131.8, 136.5, 141.3, 146.2,
    150.0, 151.4, 156.7, 159.8, 162.2, 165.5, 167.9, 171.3, 173.8, 177.3, 179.9,
    183.5, 186.2, 189.9, 192.8, 196.6, 199.5, 203.5, 206.5, 210.7, 218.1, 225.7,
    229.1, 233.6, 241.8, 250.3, 254.1
)

internal val DTMF_LOW = doubleArrayOf(697.0, 770.0, 852.0, 941.0)
internal val DTMF_HIGH = doubleArrayOf(1_209.0, 1_336.0, 1_477.0, 1_633.0)
internal val DTMF_KEYS = listOf("123A", "456B", "789C", "*0#D")

/** Potência de um tom: uma senoide de amplitude A resulta em A²/4. */
private class ToneBank(frequencies: DoubleArray, rate: Double, private val size: Int, hann: Boolean = false) {
    private val shape = DoubleArray(size) { if (hann) 0.5 - 0.5 * cos(2 * PI * it / (size - 1)) else 1.0 }
    private val cosine = Array(frequencies.size) { tone ->
        FloatArray(size) { (cos(2 * PI * frequencies[tone] * it / rate) * shape[it]).toFloat() }
    }
    private val sine = Array(frequencies.size) { tone ->
        FloatArray(size) { (sin(2 * PI * frequencies[tone] * it / rate) * shape[it]).toFloat() }
    }

    /** [start] é a amostra mais antiga de um buffer circular. */
    fun measure(samples: FloatArray, start: Int = 0): DoubleArray = DoubleArray(cosine.size) { tone ->
        var i = 0.0
        var q = 0.0
        for (index in 0 until size) {
            val value = samples[(start + index) % size]
            i += value * cosine[tone][index]
            q += value * sine[tone][index]
        }
        (i * i + q * q) / size / size
    }
}

internal class DtmfDecoder(rate: Int, private val onDigit: (Char) -> Unit) {
    private val frame = FloatArray(rate * 256 / 10_000)
    private val low = ToneBank(DTMF_LOW, rate.toDouble(), frame.size)
    private val high = ToneBank(DTMF_HIGH, rate.toDouble(), frame.size)
    private var filled = 0
    private var last: Char? = null
    private var repeats = 0

    fun accept(samples: FloatArray, count: Int) {
        for (index in 0 until count) {
            frame[filled++] = samples[index]
            if (filled == frame.size) {
                filled = 0
                val key = identify()
                repeats = if (key == last) repeats + 1 else 1
                last = key
                // Dois quadros iguais, 51 ms, confirmam o dígito, que sai uma vez só.
                if (key != null && repeats == 2) onDigit(key)
            }
        }
    }

    private fun identify(): Char? {
        val mean = frame.average()
        val total = frame.sumOf { (it - mean) * (it - mean) } / frame.size
        if (total < 1e-7) return null
        val lows = low.measure(frame)
        val highs = high.measure(frame)
        val row = lows.indices.maxBy { lows[it] }
        val column = highs.indices.maxBy { highs[it] }
        if ((lows[row] + highs[column]) * 2 < 0.6 * total) return null
        if (lows.indices.any { it != row && lows[it] > 0.15 * lows[row] }) return null
        if (highs.indices.any { it != column && highs[it] > 0.15 * highs[column] }) return null
        val twist = 10 * log10(highs[column] / lows[row])
        return if (twist in -8.0..8.0) DTMF_KEYS[row][column] else null
    }
}

/** Subtom CTCSS em janelas de 1 s, medido a cada quarto de segundo. */
internal class CtcssDetector(rate: Int, private val onTone: (Double?) -> Unit) {
    private val factor = rate / 2_000
    private val slow = rate.toDouble() / factor
    private val lowPass = List(2) { Biquad.lowPass(280.0, rate) }
    private val history = FloatArray(slow.toInt())
    private val bank = ToneBank(CTCSS_TONES, slow, history.size, hann = true)
    private var cursor = 0
    private var phase = 0
    private var received = 0L
    private var tone: Double? = null

    fun accept(samples: FloatArray, count: Int) {
        for (index in 0 until count) {
            val value = lowPass.fold(samples[index].toDouble()) { x, filter -> filter.push(x) }
            if (++phase < factor) continue
            phase = 0
            history[cursor] = value.toFloat()
            cursor = (cursor + 1) % history.size
            received++
            if (received >= history.size && received % (history.size / 4) == 0L) {
                val next = identify()
                if (next != tone) {
                    tone = next
                    onTone(next)
                }
            }
        }
    }

    private fun identify(): Double? {
        val powers = bank.measure(history, cursor)
        val best = powers.indices.maxBy { powers[it] }
        // Tons vizinhos ficam a menos de 2 Hz e também recebem parte da potência.
        val others = powers.indices.filter { it !in best - 2..best + 2 }.map { powers[it] }.sorted()
        val total = history.sumOf { it.toDouble() * it } / history.size
        if (powers[best] < 1e-8 || powers[best] < 30 * others[others.size / 2]) return null
        // Num tom puro, a janela de Hann deixa 1/8 da potência total no valor medido.
        return if (powers[best] > 0.05 * total) CTCSS_TONES[best] else null
    }
}

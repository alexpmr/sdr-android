package io.github.alexpmr.sdrandroid

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

internal class ChannelDsp(rate: Int, offset: Long, private val mode: RadioMode) {
    private val oscillator = Oscillator(-offset.toDouble(), rate)
    private val front = if (rate == 240_000) null else ComplexFir(rate, rate / 240_000, -97_000, 97_000, 53)
    private val narrow = if (mode == RadioMode.WFM) null else ComplexFir(240_000, 5, -16_000, 16_000, 81)
    private val channel = ComplexFir(
        if (mode == RadioMode.WFM) 240_000 else AUDIO_RATE, 1, mode.low, mode.high,
        if (mode == RadioMode.CW) 241 else 81
    )
    private val wfmAudio = if (mode == RadioMode.WFM) ComplexFir(240_000, 5, -15_000, 15_000, 81) else null
    private val bfo = Oscillator(750.0, AUDIO_RATE)
    private val deEmphasis = (1 - exp(-1.0 / (240_000 * 75e-6))).toFloat()
    private val voiceLowPass = (1 - exp(-2.0 * PI * 3_200 / AUDIO_RATE)).toFloat()
    private var previousI = 1f
    private var previousQ = 0f
    private var lowPass = 0f
    private var previousAudio = 0f
    private var highPass = 0f

    var levelDb = -120f
        private set

    init {
        require(rate == 240_000 || rate == 960_000)
    }

    fun process(inputI: FloatArray, inputQ: FloatArray, output: FloatArray): Int {
        var outputCount = 0
        var power = 0.0
        var measured = 0

        for (index in inputI.indices) {
            val sourceI = inputI[index]
            val sourceQ = inputQ[index]
            var i = (sourceI * oscillator.i - sourceQ * oscillator.q).toFloat()
            var q = (sourceQ * oscillator.i + sourceI * oscillator.q).toFloat()
            oscillator.step()

            if (front != null) {
                if (!front.push(i, q)) continue
                i = front.i
                q = front.q
            }
            if (narrow != null) {
                if (!narrow.push(i, q)) continue
                i = narrow.i
                q = narrow.q
            }
            channel.push(i, q)
            i = channel.i
            q = channel.q
            power += i * i + q * q
            measured++

            val sample = when (mode) {
                RadioMode.NFM -> {
                    lowPass += voiceLowPass * (fm(i, q, AUDIO_RATE, 2_500) - lowPass)
                    lowPass * 0.5f
                }
                RadioMode.WFM -> {
                    lowPass += deEmphasis * (fm(i, q, 240_000, 75_000) - lowPass)
                    val filter = checkNotNull(wfmAudio)
                    if (!filter.push(lowPass, 0f)) continue
                    filter.i * 1.6f
                }
                RadioMode.AM -> sqrt(i * i + q * q) * 2.8f
                RadioMode.USB, RadioMode.LSB -> i * 2.4f
                RadioMode.CW -> {
                    val tone = (i * bfo.i - q * bfo.q).toFloat() * 1.4f
                    bfo.step()
                    tone
                }
            }
            highPass = sample - previousAudio + 0.995f * highPass
            previousAudio = sample
            output[outputCount++] = highPass.coerceIn(-1f, 1f)
        }
        levelDb = if (measured == 0) -120f else (10 * log10(power / measured + 1e-12)).toFloat()
        return outputCount
    }

    private fun fm(i: Float, q: Float, rate: Int, deviation: Int): Float {
        val angle = atan2(q * previousI - i * previousQ, i * previousI + q * previousQ)
        previousI = i
        previousQ = q
        return (angle * rate / (2.0 * PI * deviation)).toFloat().coerceIn(-2f, 2f)
    }
}

private class Oscillator(frequency: Double, rate: Int) {
    private val stepI = cos(2 * PI * frequency / rate)
    private val stepQ = sin(2 * PI * frequency / rate)
    var i = 1.0
        private set
    var q = 0.0
        private set
    private var samples = 0

    fun step() {
        val next = i * stepI - q * stepQ
        q = q * stepI + i * stepQ
        i = next
        if (++samples == 4_096) {
            val norm = sqrt(i * i + q * q)
            i /= norm
            q /= norm
            samples = 0
        }
    }
}

private class ComplexFir(rate: Int, private val factor: Int, low: Int, high: Int, private val taps: Int) {
    private val real = FloatArray(taps)
    private val imag = FloatArray(taps)
    private val iHistory = FloatArray(taps * 2)
    private val qHistory = FloatArray(taps * 2)
    private var cursor = 0
    private var phase = 0
    private val symmetric = low == -high
    var i = 0f
        private set
    var q = 0f
        private set

    init {
        val cutoff = (high - low) / (2.0 * rate)
        val middle = (high + low) / (2.0 * rate)
        val half = taps / 2
        var sum = 0.0
        for (tap in 0 until taps) {
            val x = tap - half
            val sinc = if (x == 0) 2 * cutoff else sin(2 * PI * cutoff * x) / (PI * x)
            val window = 0.54 - 0.46 * cos(2 * PI * tap / (taps - 1))
            val coefficient = sinc * window
            val angle = 2 * PI * middle * x
            real[tap] = (coefficient * cos(angle)).toFloat()
            imag[tap] = (coefficient * sin(angle)).toFloat()
            sum += coefficient
        }
        for (tap in 0 until taps) {
            real[tap] = (real[tap] / sum).toFloat()
            imag[tap] = (imag[tap] / sum).toFloat()
        }
    }

    fun push(valueI: Float, valueQ: Float): Boolean {
        val newest = cursor + taps
        iHistory[cursor] = valueI
        iHistory[newest] = valueI
        qHistory[cursor] = valueQ
        qHistory[newest] = valueQ
        if (++cursor == taps) cursor = 0
        if (++phase < factor) return false
        phase = 0

        var accI = 0f
        var accQ = 0f
        if (symmetric) {
            for (tap in 0 until taps) {
                accI += iHistory[newest - tap] * real[tap]
                accQ += qHistory[newest - tap] * real[tap]
            }
        } else {
            for (tap in 0 until taps) {
                val inputI = iHistory[newest - tap]
                val inputQ = qHistory[newest - tap]
                accI += inputI * real[tap] - inputQ * imag[tap]
                accQ += inputQ * real[tap] + inputI * imag[tap]
            }
        }
        i = accI
        q = accQ
        return true
    }
}

internal class SpectrumFft(private val size: Int = 2_048) {
    private val bits = Integer.numberOfTrailingZeros(size)
    private val i = FloatArray(size)
    private val q = FloatArray(size)
    private val window = FloatArray(size) { index -> (0.5 - 0.5 * cos(2 * PI * index / (size - 1))).toFloat() }
    private val normal = window.sum()
    private val cosine = FloatArray(size / 2) { cos(-2 * PI * it / size).toFloat() }
    private val sine = FloatArray(size / 2) { sin(-2 * PI * it / size).toFloat() }

    fun measure(sourceI: FloatArray, sourceQ: FloatArray): FloatArray {
        for (index in 0 until size) {
            val target = Integer.reverse(index) ushr (32 - bits)
            i[target] = sourceI[index] * window[index]
            q[target] = sourceQ[index] * window[index]
        }
        var width = 2
        while (width <= size) {
            val half = width / 2
            val stride = size / width
            for (start in 0 until size step width) {
                for (x in 0 until half) {
                    val a = start + x
                    val b = a + half
                    val twiddle = x * stride
                    val real = i[b] * cosine[twiddle] - q[b] * sine[twiddle]
                    val imag = i[b] * sine[twiddle] + q[b] * cosine[twiddle]
                    i[b] = i[a] - real
                    q[b] = q[a] - imag
                    i[a] += real
                    q[a] += imag
                }
            }
            width *= 2
        }
        return FloatArray(size) { index ->
            val bin = (index + size / 2) % size
            10f * log10((i[bin] * i[bin] + q[bin] * q[bin]) / (normal * normal) + 1e-12f)
        }
    }
}

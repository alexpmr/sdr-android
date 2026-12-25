package io.github.alexpmr.sdrandroid

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

internal class ChannelDsp(
    rate: Int,
    offset: Long,
    private val mode: RadioMode,
    width: Int = mode.defaultWidth
) {
    private val passband = mode.passband(if (mode == RadioMode.CW) mode.defaultWidth else width)
    private val oscillator = Oscillator(-offset.toDouble(), rate)
    private val front = if (rate == 240_000) null else ComplexFir(rate, rate / 240_000, -97_000, 97_000, 53)
    private val narrow = if (mode == RadioMode.WFM) null else ComplexFir(240_000, 5, -16_000, 16_000, 81)
    private val channel = ComplexFir(
        if (mode == RadioMode.WFM) 240_000 else AUDIO_RATE, 1, passband.first, passband.last,
        if (width < 10_000) 241 else 81
    )
    // Um FIR estreito o bastante para CW custaria milhares de coeficientes.
    private val cwFilter = if (mode == RadioMode.CW && width < mode.defaultWidth) NarrowLowPass(width / 2.0) else null
    private val dsb = if (mode == RadioMode.DSB) DsbPhase() else null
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
            if (cwFilter != null) {
                cwFilter.push(i, q)
                i = cwFilter.i
                q = cwFilter.q
            }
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
                RadioMode.USB, RadioMode.LSB, RadioMode.RAW -> i * 2.4f
                RadioMode.DSB -> checkNotNull(dsb).demodulate(i, q) * 2.4f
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

/** Passa-baixas Butterworth de 4ª ordem aplicado a I e Q. */
private class NarrowLowPass(cutoff: Double) {
    private val sections = listOf(0.5411961, 1.3065630).map { Section(cutoff, it) }
    var i = 0f
        private set
    var q = 0f
        private set

    fun push(valueI: Float, valueQ: Float) {
        var a = valueI.toDouble()
        var b = valueQ.toDouble()
        for (section in sections) {
            section.push(a, b)
            a = section.i
            b = section.q
        }
        i = a.toFloat()
        q = b.toFloat()
    }

    private class Section(cutoff: Double, quality: Double) {
        private val omega = 2 * PI * cutoff / AUDIO_RATE
        private val alpha = sin(omega) / (2 * quality)
        private val b0 = (1 - cos(omega)) / 2 / (1 + alpha)
        private val a1 = -2 * cos(omega) / (1 + alpha)
        private val a2 = (1 - alpha) / (1 + alpha)
        private var i1 = 0.0
        private var i2 = 0.0
        private var q1 = 0.0
        private var q2 = 0.0
        var i = 0.0
            private set
        var q = 0.0
            private set

        fun push(x: Double, y: Double) {
            i = b0 * x + i1
            i1 = 2 * b0 * x - a1 * i + i2
            i2 = b0 * x - a2 * i
            q = b0 * y + q1
            q1 = 2 * b0 * y - a1 * q + q2
            q2 = b0 * y - a2 * q
        }
    }
}

/**
 * Sem portadora, a fase do DSB é desconhecida e o áudio poderia se anular.
 * O quadrado do sinal revela essa fase, que só é seguida quando as duas faixas laterais existem.
 */
private class DsbPhase {
    private val smoothing = 1 - exp(-1.0 / (AUDIO_RATE * 0.03))
    private var squareI = 0.0
    private var squareQ = 0.0
    private var power = 0.0
    private var phaseI = 1.0
    private var phaseQ = 0.0

    fun demodulate(i: Float, q: Float): Float {
        squareI += smoothing * (i * i - q * q - squareI)
        squareQ += smoothing * (2.0 * i * q - squareQ)
        power += smoothing * (i * i + q * q - power)
        if (squareI * squareI + squareQ * squareQ > 0.25 * power * power) {
            val angle = atan2(squareQ, squareI) / 2
            val nextI = cos(angle)
            val nextQ = sin(angle)
            // Meia volta de ambiguidade: fica o lado mais próximo do anterior, para não inverter o áudio.
            val sign = if (nextI * phaseI + nextQ * phaseQ < 0) -1 else 1
            phaseI = sign * nextI
            phaseQ = sign * nextQ
        }
        return (i * phaseI + q * phaseQ).toFloat()
    }
}

/** Ganho automático dos modos em que o volume acompanha a força do sinal. */
internal class AutoGain {
    private val decay = exp(-1.0 / (AUDIO_RATE * 0.3)).toFloat()
    private val attack = (1 - exp(-1.0 / (AUDIO_RATE * 0.002))).toFloat()
    private var envelope = TARGET / MAX_GAIN

    fun process(samples: FloatArray, count: Int) {
        for (index in 0 until count) {
            val level = kotlin.math.abs(samples[index])
            envelope = if (level > envelope) envelope + attack * (level - envelope) else maxOf(level, envelope * decay)
            samples[index] = (samples[index] * minOf(TARGET / maxOf(envelope, 1e-6f), MAX_GAIN)).coerceIn(-1f, 1f)
        }
    }

    companion object {
        const val TARGET = 0.4f
        const val MAX_GAIN = 200f
        fun appliesTo(mode: RadioMode) = mode != RadioMode.NFM && mode != RadioMode.WFM
    }
}

/** Nível de abertura do squelch automático, calculado do ruído do espectro em vez do próprio canal. */
internal class NoiseSquelch {
    private var noiseDb = Float.NaN

    fun update(spectrum: FloatArray) {
        val sorted = spectrum.copyOf().apply { sort() }
        val measured = sorted[sorted.size / 4] + 1f
        noiseDb = if (noiseDb.isNaN()) measured else noiseDb + 0.2f * (measured - noiseDb)
    }

    fun reset() {
        noiseDb = Float.NaN
    }

    /** Nulo até o primeiro espectro. Canais estreitos oscilam mais e pedem margem maior. */
    fun threshold(rate: Int, bins: Int, width: Int, open: Boolean): Float? {
        if (noiseDb.isNaN()) return null
        // A janela de Hann faz cada ponto da FFT receber o ruído de 1,5 ponto.
        val channel = noiseDb + 10 * log10(width / (1.5f * rate / bins))
        return channel + 6 + 10 / sqrt(maxOf(1f, width * 0.02f)) - if (open) 2 else 0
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

/** Taxa do IQ entregue ao detector de modo. */
internal const val MODE_RATE = 240_000

/** Traz para 0 Hz o que está em [offset], filtra e reduz a taxa em [factor] vezes. */
internal class Baseband(rate: Int, offset: Double, private val factor: Int, low: Int, high: Int, taps: Int) {
    private val oscillator = Oscillator(-offset, rate)
    private val fir = ComplexFir(rate, factor, low, high, taps)

    fun process(inputI: FloatArray, inputQ: FloatArray, output: (Float, Float) -> Unit) {
        for (index in inputI.indices) {
            val i = inputI[index] * oscillator.i - inputQ[index] * oscillator.q
            val q = inputQ[index] * oscillator.i + inputI[index] * oscillator.q
            oscillator.step()
            if (fir.push(i.toFloat(), q.toFloat())) output(fir.i, fir.q)
        }
    }

    fun filter(inputI: FloatArray, inputQ: FloatArray): Pair<FloatArray, FloatArray> {
        val i = FloatArray(inputI.size / factor)
        val q = FloatArray(inputI.size / factor)
        var count = 0
        process(inputI, inputQ) { x, y ->
            i[count] = x
            q[count++] = y
        }
        return i to q
    }
}

/** Junta [seconds] de IQ em volta do VFO para o detector de modo. */
internal class ModeCapture(rate: Int, offset: Long, seconds: Double) {
    private val baseband = Baseband(rate, offset.toDouble(), rate / MODE_RATE, -110_000, 110_000, 97)
    val i = FloatArray((MODE_RATE * seconds).toInt())
    val q = FloatArray(i.size)
    private var count = 0

    /** Verdadeiro quando a captura se completa. */
    fun add(inputI: FloatArray, inputQ: FloatArray): Boolean {
        baseband.process(inputI, inputQ) { x, y ->
            if (count < i.size) {
                i[count] = x
                q[count++] = y
            }
        }
        return count == i.size
    }
}

/** Com [frame] menor que [size], só o trecho de [frame] amostras recebe a janela e o resto fica em zero. */
internal class SpectrumFft(private val size: Int = 2_048, private val frame: Int = size) {
    private val bits = Integer.numberOfTrailingZeros(size)
    private val i = FloatArray(size)
    private val q = FloatArray(size)
    private val window = FloatArray(frame) { index -> (0.5 - 0.5 * cos(2 * PI * index / (frame - 1))).toFloat() }
    private val normal = window.sum()
    private val cosine = FloatArray(size / 2) { cos(-2 * PI * it / size).toFloat() }
    private val sine = FloatArray(size / 2) { sin(-2 * PI * it / size).toFloat() }

    private val total = FloatArray(size)
    private var transforms = 0

    fun measure(sourceI: FloatArray, sourceQ: FloatArray): FloatArray {
        transform(sourceI, sourceQ, 0)
        return FloatArray(size) { decibels(power(it)) }
    }

    /** Soma à média do espectro dois trechos do bloco. A média revela sinais que um só cálculo esconde. */
    fun accumulate(sourceI: FloatArray, sourceQ: FloatArray) {
        for (start in intArrayOf(0, sourceI.size - size)) {
            transform(sourceI, sourceQ, start)
            for (index in total.indices) total[index] += power(index)
            transforms++
        }
    }

    fun average(): FloatArray {
        val result = FloatArray(size) { decibels(total[it] / maxOf(transforms, 1)) }
        reset()
        return result
    }

    fun reset() {
        total.fill(0f)
        transforms = 0
    }

    private fun power(index: Int): Float {
        val bin = (index + size / 2) % size
        return (i[bin] * i[bin] + q[bin] * q[bin]) / (normal * normal)
    }

    private fun decibels(power: Float) = 10f * log10(power + 1e-12f)

    private fun transform(sourceI: FloatArray, sourceQ: FloatArray, start: Int) {
        if (frame < size) {
            i.fill(0f)
            q.fill(0f)
        }
        for (index in 0 until frame) {
            val target = Integer.reverse(index) ushr (32 - bits)
            i[target] = sourceI[start + index] * window[index]
            q[target] = sourceQ[start + index] * window[index]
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
    }
}

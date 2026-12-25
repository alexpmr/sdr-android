package io.github.alexpmr.sdrandroid

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Quanto do ruído contínuo é retirado. [floor] é o menor ganho aplicado a cada faixa do espectro. */
internal enum class NoiseReduction(val label: String, val floor: Float, val strength: Float) {
    OFF("Desligada", 1f, 0f),
    SOFT("Suave", 0.35f, 1f),
    STRONG("Forte", 0.12f, 2.5f)
}

/** Curvas do app para PC, em dB para cada frequência de [Equalizer.BANDS]. */
internal enum class EqPreset(val label: String, val gains: List<Int>) {
    FLAT("Plano", List(8) { 0 }),
    VOICE("Voz (SSB/FM)", listOf(-12, -6, 0, 3, 4, 3, -3, -12)),
    CLEAR("Voz clara", listOf(-6, -3, 0, 2, 4, 5, 2, -6)),
    BASS("Graves", listOf(6, 4, 2, 0, 0, 0, 0, 0)),
    MUSIC("Música (WFM)", listOf(4, 2, 0, -1, 0, 1, 3, 4)),
    PHONE("Telefonia", listOf(-20, -10, 0, 0, 2, 0, -10, -20))
}

internal val NOTCH_RANGE = 100..10_000

internal data class AudioOptions(
    val noise: NoiseReduction = NoiseReduction.OFF,
    /** Tom a remover, em Hz. */
    val notch: Int? = null,
    val equalizer: EqPreset = EqPreset.FLAT
)

/** Trata o áudio que vai para a saída e para a gravação. Os decodificadores recebem o áudio original. */
internal class AudioProcessor(private val options: AudioOptions, rate: Int = AUDIO_RATE) {
    private val denoiser = if (options.noise == NoiseReduction.OFF) null else Denoiser(options.noise)
    private val filters = buildList {
        options.notch?.let { add(Biquad.notch(it.toDouble(), 8.0, rate)) }
        for ((frequency, gain) in Equalizer.BANDS.zip(options.equalizer.gains)) {
            if (gain != 0) add(Biquad.peaking(frequency.toDouble(), gain.toDouble(), 1.1, rate))
        }
    }

    fun matches(other: AudioOptions) = options == other

    fun process(samples: FloatArray, count: Int) {
        if (denoiser == null && filters.isEmpty()) return
        // O notch vem antes, para um apito não ser confundido com voz pela redução de ruído.
        for (filter in filters) for (index in 0 until count) samples[index] = filter.push(samples[index].toDouble()).toFloat()
        denoiser?.process(samples, count)
        for (index in 0 until count) samples[index] = samples[index].coerceIn(-1f, 1f)
    }
}

internal object Equalizer {
    val BANDS = listOf(100, 200, 400, 800, 1_600, 3_200, 6_400, 12_000)
}

/** Filtro de 2ª ordem, com as fórmulas do Audio EQ Cookbook. */
internal class Biquad private constructor(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) {
    private val b0 = b0 / a0
    private val b1 = b1 / a0
    private val b2 = b2 / a0
    private val a1 = a1 / a0
    private val a2 = a2 / a0
    private var s1 = 0.0
    private var s2 = 0.0

    fun push(x: Double): Double {
        val y = b0 * x + s1
        s1 = b1 * x - a1 * y + s2
        s2 = b2 * x - a2 * y
        return y
    }

    companion object {
        fun notch(frequency: Double, quality: Double, rate: Int): Biquad {
            val (c, alpha) = shape(frequency, quality, rate)
            return Biquad(1.0, -2 * c, 1.0, 1 + alpha, -2 * c, 1 - alpha)
        }

        fun peaking(frequency: Double, gainDb: Double, quality: Double, rate: Int): Biquad {
            val (c, alpha) = shape(frequency, quality, rate)
            val a = 10.0.pow(gainDb / 40)
            return Biquad(1 + alpha * a, -2 * c, 1 - alpha * a, 1 + alpha / a, -2 * c, 1 - alpha / a)
        }

        fun lowPass(frequency: Double, rate: Int, quality: Double = 0.7071): Biquad {
            val (c, alpha) = shape(frequency, quality, rate)
            return Biquad((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + alpha, -2 * c, 1 - alpha)
        }

        fun highPass(frequency: Double, rate: Int, quality: Double = 0.7071): Biquad {
            val (c, alpha) = shape(frequency, quality, rate)
            return Biquad((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + alpha, -2 * c, 1 - alpha)
        }

        private fun shape(frequency: Double, quality: Double, rate: Int): Pair<Double, Double> {
            val omega = 2 * PI * frequency / rate
            return cos(omega) to sin(omega) / (2 * quality)
        }
    }
}

/**
 * Redução de ruído por espectro: o piso de cada faixa é o menor nível visto há pouco,
 * e só passa inteiro o que fica acima dele. Atrasa o áudio em [SIZE] amostras, 11 ms.
 */
private class Denoiser(private val level: NoiseReduction) {
    private val window = FloatArray(SIZE) { sqrt(0.5 - 0.5 * cos(2 * PI * it / SIZE)).toFloat() }
    private val fft = Fft(SIZE)
    private val input = FloatArray(SIZE)
    private val output = FloatArray(SIZE)
    private val real = FloatArray(SIZE)
    private val imag = FloatArray(SIZE)
    private val power = FloatArray(BINS)
    private val recentLow = FloatArray(BINS) { Float.MAX_VALUE }
    private val olderLow = FloatArray(BINS) { Float.MAX_VALUE }
    private val gain = FloatArray(BINS) { 1f }
    private var filled = 0
    private var frames = 0

    fun process(samples: FloatArray, count: Int) {
        for (index in 0 until count) {
            input[HOP + filled] = samples[index]
            samples[index] = output[filled]
            if (++filled == HOP) {
                filled = 0
                transform()
            }
        }
    }

    private fun transform() {
        for (index in 0 until SIZE) {
            real[index] = input[index] * window[index]
            imag[index] = 0f
        }
        fft.forward(real, imag)
        if (++frames % MEMORY == 0) {
            recentLow.copyInto(olderLow)
            recentLow.fill(Float.MAX_VALUE)
        }
        for (bin in 0 until BINS) {
            val now = real[bin] * real[bin] + imag[bin] * imag[bin]
            power[bin] = if (frames == 1) now else power[bin] + 0.2f * (now - power[bin])
            recentLow[bin] = minOf(recentLow[bin], power[bin])
            // O mínimo de uma média curta fica abaixo da média do ruído.
            val noise = minOf(recentLow[bin], olderLow[bin]) * 2f * level.strength
            val wanted = maxOf(level.floor, 1 - noise / maxOf(power[bin], now, 1e-20f))
            gain[bin] += (if (wanted > gain[bin]) 0.6f else 0.25f) * (wanted - gain[bin])
        }
        for (bin in 0 until BINS) {
            val smooth = (gain[maxOf(bin - 1, 0)] + 2 * gain[bin] + gain[minOf(bin + 1, BINS - 1)]) / 4
            real[bin] *= smooth
            imag[bin] *= smooth
            if (bin in 1 until SIZE / 2) {
                real[SIZE - bin] = real[bin]
                imag[SIZE - bin] = -imag[bin]
            }
        }
        // A transformada inversa é a direta com as partes trocadas.
        fft.forward(imag, real)
        input.copyInto(input, 0, HOP, SIZE)
        for (index in 0 until HOP) {
            output[index] = output[HOP + index] + real[index] * window[index] / SIZE
            output[HOP + index] = real[HOP + index] * window[HOP + index] / SIZE
        }
    }

    private companion object {
        const val SIZE = 512
        const val HOP = SIZE / 2
        const val BINS = HOP + 1
        /** Quadros de 5 ms em cada metade da memória do piso, cerca de 1 s. */
        const val MEMORY = 190
    }
}

internal class Fft(private val size: Int) {
    private val bits = Integer.numberOfTrailingZeros(size)
    private val cosine = FloatArray(size / 2) { cos(-2 * PI * it / size).toFloat() }
    private val sine = FloatArray(size / 2) { sin(-2 * PI * it / size).toFloat() }

    fun forward(real: FloatArray, imag: FloatArray) {
        for (index in 0 until size) {
            val target = Integer.reverse(index) ushr (32 - bits)
            if (target > index) {
                real[index] = real[target].also { real[target] = real[index] }
                imag[index] = imag[target].also { imag[target] = imag[index] }
            }
        }
        var width = 2
        while (width <= size) {
            val half = width / 2
            val stride = size / width
            for (start in 0 until size step width) for (offset in 0 until half) {
                val a = start + offset
                val b = a + half
                val wr = cosine[offset * stride]
                val wi = sine[offset * stride]
                val r = real[b] * wr - imag[b] * wi
                val i = real[b] * wi + imag[b] * wr
                real[b] = real[a] - r
                imag[b] = imag[a] - i
                real[a] += r
                imag[a] += i
            }
            width *= 2
        }
    }
}

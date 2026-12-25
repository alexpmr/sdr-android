package io.github.alexpmr.sdrandroid

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

/** Resultado da análise: modo, largura ocupada e deslocamento da portadora em relação ao VFO, em Hz. */
internal data class ModeGuess(
    val mode: RadioMode,
    val occupied: Double,
    val offset: Double,
    val confidence: Double,
    val reason: String
) {
    /** Abaixo disso, o modo atual continua, como no app para PC. */
    val certain get() = confidence >= 0.55

    /** Sintonia no sinal. O VFO só anda quando o desvio atrapalha a recepção, para não sair do canal. */
    fun apply(tuning: Tuning): Tuning {
        val step = defaultStep(tuning.copy(mode = mode))
        val exact = tuning.frequency + offset
        val frequency = when (mode) {
            RadioMode.USB, RadioMode.LSB, RadioMode.CW -> if (abs(offset) < 20) tuning.frequency else (exact / 10).roundToLong() * 10
            else -> {
                val tolerance = when (mode) {
                    RadioMode.WFM -> 40_000.0
                    RadioMode.AM -> 600.0
                    else -> 1_500.0
                }
                val snapped = snapFrequency(exact, step, mode)
                when {
                    abs(offset) <= tolerance -> tuning.frequency
                    abs(snapped - exact) <= tolerance -> snapped
                    else -> (exact / 100).roundToLong() * 100
                }
            }
        }
        val needed = when (mode) {
            RadioMode.WFM, RadioMode.NFM -> occupied
            RadioMode.AM -> occupied * 1.1
            else -> 0.0
        }
        val width = when (mode) {
            RadioMode.CW -> 500
            RadioMode.USB, RadioMode.LSB -> mode.defaultWidth
            else -> mode.widths.firstOrNull { it >= needed } ?: mode.widths.last()
        }
        return tuning.copy(frequency = frequency.coerceIn(MIN_FREQUENCY, MAX_FREQUENCY), mode = mode, width = width)
    }
}

/**
 * Detecta o modo do sinal sintonizado pela largura ocupada, portadora, envoltória e harmônicos da voz.
 * Segue o `detect_mode` do app para PC e recebe IQ a [MODE_RATE] centrado no VFO.
 */
internal object ModeDetector {
    /** Onde procurar o sinal, em relação ao VFO. Mais longe do que isso é outro canal. */
    private const val REACH = 3_000.0
    private const val VOICE_RATE = 8_000

    /** [dc] é a posição do pico central do dongle em relação ao VFO, que não é sinal; nulo se a fonte não o tem. */
    fun detect(i: FloatArray, q: FloatArray, dc: Double? = null): ModeGuess? {
        val coarse = Spectrum(i, q, 4_096, dc)
        coarse.occupied(102_000.0, 10.0)?.let {
            if (it.width > 60_000) return ModeGuess(
                RadioMode.WFM, it.width, it.center, 0.9, "sinal de ${kilohertz(it.width)}"
            )
        }
        val band = coarse.occupied(40_000.0, 12.0) ?: return null
        val width = band.width
        val center = band.center
        // Em FM estreito, o canal vizinho pode chegar perto do VFO, mas o meio dele fica a 12,5 kHz.
        if (abs(center) > 6_000) return null

        val envelope = envelope(i, q, center, max(width, 300.0) * 1.15)
        val mean = envelope.average()
        val variation = sqrt(envelope.sumOf { (it - mean) * (it - mean) } / envelope.size) / (mean + 1e-12)
        val strong = percentile(envelope.copyOf().apply { sort() }, 95.0)
        val keyed = envelope.count { it < 0.25 * strong } / envelope.size.toDouble()
        val (carrier, share) = Spectrum(i, q, 16_384, dc).peak(band)

        if (width < 3_000 && keyed > 0.15 && (share > 0.2 || width < 700)) {
            return ModeGuess(RadioMode.CW, width, carrier, 0.85, "portadora manipulada")
        }
        // Pode ser um rádio em FM sem áudio ou uma portadora do próprio dongle: espera a modulação.
        if (width < 700) return ModeGuess(RadioMode.CW, width, carrier, 0.4, "portadora sem modulação")
        if (variation < 0.35 && width in 3_000.0..30_000.0) {
            return ModeGuess(RadioMode.NFM, width, center, 0.85, "envoltória constante, ${kilohertz(width)}")
        }
        if (share > 0.25 && width > 1_000 && abs((carrier - band.low) - (band.high - carrier)) < 0.35 * width) {
            return ModeGuess(RadioMode.AM, width, carrier, 0.8, "portadora com duas faixas laterais, ${kilohertz(width)}")
        }
        if (width in 1_200.0..4_500.0 && share < 0.25) {
            val (mode, position) = sideband(i, q, band)
                ?: return ModeGuess(RadioMode.USB, width, 0.0, 0.0, "voz sem portadora")
            return ModeGuess(mode, width, position, 0.8, "voz sem portadora, ${kilohertz(width)}")
        }
        if (width <= 30_000 && variation < 0.5) return ModeGuess(RadioMode.NFM, width, center, 0.5, "provável FM")
        return ModeGuess(RadioMode.AM, width, center, 0.4, "sinal de ${kilohertz(width)}")
    }

    private fun kilohertz(value: Double) = hertz((value / 100).roundToLong() * 100)

    private data class Occupied(val low: Double, val high: Double) {
        val width get() = high - low
        val center get() = (low + high) / 2
    }

    /** Espectro médio, em trechos com metade de sobreposição. */
    private class Spectrum(i: FloatArray, q: FloatArray, private val size: Int, dc: Double?) {
        private val step = MODE_RATE / size.toDouble()
        private val levels: FloatArray

        init {
            val fft = SpectrumFft(size)
            val span = size + size / 2
            for (start in 0..i.size - span step size) {
                fft.accumulate(i.copyOfRange(start, start + span), q.copyOfRange(start, start + span))
            }
            levels = fft.average()
            if (dc != null) {
                // Troca o pico de DC pela reta entre os vizinhos dele.
                val reach = 3 + (200 / step).toInt()
                val from = index(dc) - reach
                val to = index(dc) + reach
                if (from >= 0 && to < size) for (at in from + 1 until to) {
                    levels[at] = levels[from] + (levels[to] - levels[from]) * (at - from) / (to - from)
                }
            }
        }

        private fun index(frequency: Double) = (frequency / step).roundToInt() + size / 2
        private fun frequency(index: Int) = (index - size / 2) * step

        /** Bordas do sinal mais próximo do VFO, unindo partes separadas por até 1,2 kHz. */
        fun occupied(search: Double, threshold: Double): Occupied? {
            val from = index(-search)
            val to = index(search)
            val half = (150 / step).roundToInt() / 2
            val smooth = FloatArray(to - from + 1) { at ->
                var sum = 0f
                for (near in -half..half) sum += levels[(from + at + near).coerceIn(from, to)]
                sum / (2 * half + 1)
            }
            val floor = percentile(smooth.copyOf().apply { sort() }, 5.0)
            val limit = max(floor + threshold, smooth.max() - 35.0)
            val above = smooth.indices.filter { smooth[it] > limit }
            val near = above.minByOrNull { abs(frequency(from + it)) } ?: return null
            if (abs(frequency(from + near)) > REACH) return null
            val gap = (1_200 / step).toInt()
            val at = above.indexOf(near)
            var low = at
            while (low > 0 && above[low] - above[low - 1] <= gap) low--
            var high = at
            while (high < above.lastIndex && above[high + 1] - above[high] <= gap) high++
            return Occupied(frequency(from + above[low]), frequency(from + above[high]))
        }

        /** Posição do ponto mais forte e a parte da potência do sinal que ele concentra. */
        fun peak(band: Occupied): Pair<Double, Double> {
            var total = 0.0
            var best = index(band.low)
            for (at in index(band.low)..index(band.high)) {
                total += linear(levels[at])
                if (levels[at] > levels[best]) best = at
            }
            return frequency(best) to linear(levels[best]) / total
        }

        private fun linear(level: Float) = exp(level / 10.0 * LN10)
    }

    private fun envelope(i: FloatArray, q: FloatArray, center: Double, width: Double): FloatArray {
        val factor = 4
        val half = (width / 2).coerceAtMost(28_000.0).toInt()
        val (x, y) = Baseband(MODE_RATE, center, factor, -half, half, 255).filter(i, q)
        val settled = 300 / factor
        return FloatArray(x.size - settled) { sqrt(x[it + settled] * x[it + settled] + y[it + settled] * y[it + settled]) }
    }

    /** Lado e portadora da voz: os harmônicos só se ancoram numa portadora fixa no lado certo. */
    private fun sideband(i: FloatArray, q: FloatArray, band: Occupied): Pair<RadioMode, Double>? =
        listOf(RadioMode.USB to band.low - 300, RadioMode.LSB to band.high + 300).mapNotNull { (mode, carrier) ->
            val factor = MODE_RATE / VOICE_RATE
            val (x, y) = Baseband(MODE_RATE, carrier, factor, -3_800, 3_800, 601).filter(i, q)
            // Espelhada, a voz em LSB vira USB.
            if (mode == RadioMode.LSB) for (at in y.indices) y[at] = -y[at]
            voiceOffset(x, y)?.let { (offset, strength) ->
                Triple(mode, carrier + if (mode == RadioMode.LSB) -offset else offset, strength)
            }
        }.maxByOrNull { it.third }?.let { it.first to it.second }

    /**
     * Erro de sintonia de uma voz em USB e a força dos harmônicos. A voz sonora tem harmônicos em `erro + k·f0`;
     * como f0 varia com a entonação e o erro não, só o erro verdadeiro se mantém ao somar vários trechos.
     */
    private fun voiceOffset(x: FloatArray, y: FloatArray): Pair<Double, Double>? {
        val frame = 512
        val size = 4_096
        val count = (x.size - frame) / (frame / 2) + 1
        if (count < 7) return null
        val step = VOICE_RATE / size.toDouble()
        val first = (-1_000 / step).toInt()
        val bins = (3_950 / step).toInt() - first + 1
        val fft = SpectrumFft(size, frame)
        val power = Array(count) { number ->
            val start = number * frame / 2
            val measured = fft.measure(x.copyOfRange(start, start + frame), y.copyOfRange(start, start + frame))
            FloatArray(bins) { measured[size / 2 + first + it] }
        }
        // Destaca os picos em relação ao entorno de 150 Hz.
        val peaks = Array(count) { number ->
            val around = medians(power[number], 77)
            FloatArray(bins) { (power[number][it] - around[it]).coerceIn(0f, 20f) }
        }
        val energy = FloatArray(count) { power[it].max() }
        val sharpness = FloatArray(count) { peaks[it].average().toFloat() }
        val quiet = percentile(energy.copyOf().apply { sort() }, 40.0)
        val dull = percentile(sharpness.copyOf().apply { sort() }, 30.0)
        val voiced = (0 until count).filter { energy[it] > quiet && sharpness[it] > dull }
        if (voiced.size < 8) return null

        // O filtro do transmissor corta em cerca de 300 Hz, o que separa o erro certo dos vizinhos em ± f0.
        val mean = FloatArray(bins) { at -> (10 * log10(voiced.sumOf { exp(power[it][at] / 10.0 * LN10) } / voiced.size + 1e-12)).toFloat() }
        val smooth = FloatArray(bins) { at -> (-4..4).sumOf { mean[(at + it).coerceIn(0, bins - 1)].toDouble() }.toFloat() / 9 }
        val floor = percentile(smooth.copyOf().apply { sort() }, 20.0)
        val edge = (first + smooth.indices.first { smooth[it] >= floor + 0.5 * (smooth.max() - floor) }) * step - 300

        fun score(offset: Double): Double = voiced.sumOf { number ->
            val levels = peaks[number]
            fun level(frequency: Double): Double {
                val position = frequency / step - first
                val at = position.toInt().coerceIn(0, bins - 2)
                val part = (position - at).coerceIn(0.0, 1.0)
                return levels[at] * (1 - part) + levels[at + 1] * part
            }
            var best = Double.NEGATIVE_INFINITY
            var pitch = 75.0
            while (pitch < 330) {
                var sum = 0.0
                var used = 0
                var harmonic = kotlin.math.ceil(300 / pitch).toInt()
                while (harmonic * pitch <= 2_800) {
                    sum += level(offset + harmonic * pitch) - level(offset + (harmonic + 0.5) * pitch)
                    used++
                    harmonic++
                }
                best = max(best, sum / used)
                pitch += 2
            }
            best
        } / voiced.size

        val offsets = DoubleArray(121) { -600.0 + it * 10 }
        val scores = DoubleArray(offsets.size) { score(offsets[it]) }
        val strength = scores.max()
        if (strength < 6) return null // Ruído, portadora ou dados: não há harmônicos de voz.
        val median = scores.sorted()[scores.size / 2]
        val best = offsets.indices.maxBy {
            val distance = (offsets[it] - edge) / 90
            max(0.0, (scores[it] - median) / (strength - median + 1e-9)) * (0.35 + 0.65 * exp(-0.5 * distance * distance))
        }
        val fine = (-10..10).map { offsets[best] + it }.maxBy(::score)
        return fine to strength
    }

    /** Mediana móvel, com zeros além das bordas. */
    private fun medians(values: FloatArray, window: Int): FloatArray {
        val sorted = FloatArray(window)
        val half = window / 2
        fun at(index: Int) = values.getOrElse(index) { 0f }
        for (index in 0 until window) sorted[index] = at(index - half)
        sorted.sort()
        return FloatArray(values.size) { center ->
            if (center > 0) {
                var place = sorted.binarySearch(at(center - half - 1))
                val next = at(center + half)
                while (place + 1 < window && sorted[place + 1] < next) sorted[place] = sorted[++place]
                while (place > 0 && sorted[place - 1] > next) sorted[place] = sorted[--place]
                sorted[place] = next
            }
            sorted[half]
        }
    }

    private fun percentile(sorted: FloatArray, percent: Double): Double {
        val position = percent / 100 * (sorted.size - 1)
        val at = position.toInt().coerceAtMost(sorted.size - 2)
        return sorted[at] + (sorted[at + 1] - sorted[at]) * (position - at)
    }

    private const val LN10 = 2.302585092994046
}

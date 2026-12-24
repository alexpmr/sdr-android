package io.github.alexpmr.sdrandroid

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToLong

internal data class SpectrumWindow(val low: Double, val high: Double) {
    val width get() = high - low
    val center get() = (low + high) / 2

    fun frequencyAt(fraction: Double): Double = low + width * fraction
}

internal class SpectrumViewport {
    private var captureCenter = 0L
    private var captureRate = 1
    private var middle = 0.0
    private var fraction = 1.0
    val zoom get() = 1.0 / fraction
    private val captureLow get() = captureCenter - captureRate / 2.0
    private val width get() = captureRate * fraction
    val window get() = SpectrumWindow(middle - width / 2, middle + width / 2)

    /** Quanto a janela passou do IQ recebido, em Hz. Só deixa de ser zero depois de [pan]. */
    val overflow: Double
        get() = window.let {
            val left = it.low - captureLow
            val right = it.high - (captureLow + captureRate)
            if (left < -1) left else if (right > 1) right else 0.0
        }

    /** Centro de captura que volta a cobrir a janela. */
    val wantedCenter: Long
        get() = (captureCenter + overflow).roundToLong().coerceIn(MIN_FREQUENCY, MAX_FREQUENCY)

    /** Muda o IQ recebido e mantém a frequência em vista. [hold] preserva a janela que saiu dele. */
    fun setCapture(center: Long, rate: Int, hold: Boolean = false) {
        if (captureRate != rate) middle = center.toDouble()
        captureCenter = center
        captureRate = rate
        if (!hold) setMiddle(middle)
    }

    fun show(frequency: Long) {
        if (frequency.toDouble() !in window.low..window.high) setMiddle(frequency.toDouble())
    }

    fun pinch(factor: Double, focalFraction: Double, free: Boolean = false) {
        if (!factor.isFinite() || factor <= 0) return
        val focal = focalFraction.coerceIn(0.0, 1.0)
        val anchor = window.frequencyAt(focal)
        fraction = (fraction / factor).coerceIn(1.0 / 16, 1.0)
        val target = anchor + width * (0.5 - focal)
        if (free) middle = target else setMiddle(target)
    }

    fun drag(deltaFraction: Double) {
        setMiddle(middle - deltaFraction * width)
    }

    /** Arraste que pode passar da borda do IQ recebido. */
    fun pan(deltaFraction: Double) {
        middle = (middle - deltaFraction * width).coerceIn(MIN_FREQUENCY.toDouble(), MAX_FREQUENCY.toDouble())
    }

    fun reset() {
        fraction = 1.0
        middle = captureCenter.toDouble()
    }

    private fun setMiddle(value: Double) {
        val slack = captureRate * (1 - fraction) / 2
        middle = value.coerceIn(captureCenter - slack, captureCenter + slack)
    }
}

internal data class SignalHit(
    val frequency: Long,
    val levelDb: Float,
    val low: Long = frequency,
    val high: Long = frequency
)

internal object SpectrumScanner {
    /** Destaque sobre o piso, em dB: um só cálculo da FFT varia muito mais que a média usada no rádio. */
    const val SINGLE_SNR = 19f
    const val RADIO_SNR = 11f
    private const val DC_GUARD = 3_000

    fun find(frame: RadioFrame, window: SpectrumWindow, mode: RadioMode): List<SignalHit> =
        find(frame, window, mode.defaultWidth)

    fun find(frame: RadioFrame, window: SpectrumWindow, bandwidth: Int, snr: Float = SINGLE_SNR): List<SignalHit> {
        val levels = frame.spectrum
        if (levels.size < 8) return emptyList()
        val binHz = frame.rate.toDouble() / levels.size
        val captureLow = frame.center - frame.rate / 2.0
        val first = ceil((window.low - captureLow) / binHz).toInt().coerceIn(2, levels.lastIndex - 1)
        val last = floor((window.high - captureLow) / binHz).toInt().coerceIn(first, levels.lastIndex - 1)
        if (last - first < 3) return emptyList()

        val background = levels.copyOfRange(first, last + 1).apply { sort() }
        val floorDb = background[background.size / 3]
        val threshold = maxOf(-105f, floorDb + maxOf(snr - 4, 8f))
        val gap = ceil(maxOf(binHz * 2, bandwidth * 0.32) / binHz).toInt()
        val hits = mutableListOf<SignalHit>()
        var groupStart = -1
        var groupEnd = -1
        var peak = -120f

        fun finishGroup() {
            if (groupStart < 0) return
            var power = 0.0
            var position = 0.0
            for (bin in groupStart..groupEnd) {
                if (levels[bin] < threshold) continue
                val weight = 10.0.pow((levels[bin] - peak) / 10.0)
                power += weight
                position += bin * weight
            }
            if (power <= 0 || peak < floorDb + snr) return
            val frequency = (captureLow + binHz * position / power).roundToLong()
            // Um traço fino no centro é o pico de DC do próprio dongle.
            if (frame.scale == SpectrumScale.RF && abs(frequency - frame.center) < DC_GUARD &&
                (groupEnd - groupStart) * binHz < DC_GUARD) return
            hits += SignalHit(
                frequency, peak,
                (captureLow + binHz * groupStart).roundToLong(), (captureLow + binHz * groupEnd).roundToLong()
            )
        }

        for (bin in first..last) {
            if (!levels[bin].isFinite() || levels[bin] < threshold) continue
            if (groupStart < 0 || bin - groupEnd > gap) {
                finishGroup()
                groupStart = bin
                peak = -120f
            }
            groupEnd = bin
            peak = maxOf(peak, levels[bin])
        }
        finishGroup()
        return hits.sortedByDescending { it.levelDb }
    }

    fun choose(
        hits: List<SignalHit>,
        target: Long,
        window: SpectrumWindow,
        mode: RadioMode,
        width: Int = mode.defaultWidth
    ): SignalHit? {
        val reference = target.toDouble().coerceIn(window.low, window.high)
        val neighborhood = maxOf(width.toDouble(), window.width * 0.06)
        val nearest = hits.minByOrNull { abs(it.frequency - reference) }
        return nearest?.takeIf { abs(it.frequency - reference) <= neighborhood } ?: hits.firstOrNull()
    }

    /** Frequência de sintonia do sinal, no passo da banda. Em USB e LSB, a portadora fica ao lado da voz. */
    fun place(hit: SignalHit, tuning: Tuning): Long {
        val raw = when (tuning.mode) {
            RadioMode.USB -> hit.low - RadioMode.USB.low
            RadioMode.LSB -> hit.high - RadioMode.LSB.high
            else -> hit.frequency
        }
        val step = defaultStep(tuning)
        return if (step == AIR_STEP) snapFrequency(raw.toDouble(), step, tuning.mode)
        else (raw.toDouble() / step).roundToLong().times(step).coerceIn(MIN_FREQUENCY, MAX_FREQUENCY)
    }
}

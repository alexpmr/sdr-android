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
    private var middle = 0.5
    private var fraction = 1.0
    val zoom get() = 1.0 / fraction
    val leftFraction get() = middle - fraction / 2
    val rightFraction get() = middle + fraction / 2
    val window: SpectrumWindow
        get() {
            val start = captureCenter - captureRate / 2.0
            return SpectrumWindow(start + captureRate * leftFraction, start + captureRate * rightFraction)
        }

    fun setCapture(center: Long, rate: Int) {
        if (captureCenter == center && captureRate == rate) return
        captureCenter = center
        captureRate = rate
        middle = 0.5
    }

    fun pinch(factor: Double, focalFraction: Double) {
        if (!factor.isFinite() || factor <= 0) return
        val focal = focalFraction.coerceIn(0.0, 1.0)
        val anchor = leftFraction + fraction * focal
        fraction = (fraction / factor).coerceIn(1.0 / 16, 1.0)
        setMiddle(anchor + fraction * (0.5 - focal))
    }

    fun drag(deltaFraction: Double) {
        setMiddle(middle - deltaFraction * fraction)
    }

    fun reset() {
        fraction = 1.0
        middle = 0.5
    }

    private fun setMiddle(value: Double) {
        middle = value.coerceIn(fraction / 2, 1.0 - fraction / 2)
    }
}

internal data class SignalHit(val frequency: Long, val levelDb: Float)

internal object SpectrumScanner {
    fun find(frame: RadioFrame, window: SpectrumWindow, mode: RadioMode): List<SignalHit> =
        find(frame, window, mode.defaultWidth)

    fun find(frame: RadioFrame, window: SpectrumWindow, bandwidth: Int): List<SignalHit> {
        val levels = frame.spectrum
        if (levels.size < 8) return emptyList()
        val binHz = frame.rate.toDouble() / levels.size
        val captureLow = frame.center - frame.rate / 2.0
        val first = ceil((window.low - captureLow) / binHz).toInt().coerceIn(2, levels.lastIndex - 1)
        val last = floor((window.high - captureLow) / binHz).toInt().coerceIn(first, levels.lastIndex - 1)
        if (last - first < 3) return emptyList()

        val background = levels.copyOfRange(first, last + 1).apply { sort() }
        val floorDb = background[background.size / 3]
        val threshold = maxOf(-91f, floorDb + 15f)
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
            if (power > 0 && peak >= floorDb + 19f) {
                hits += SignalHit((captureLow + binHz * position / power).roundToLong(), peak)
            }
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

    fun tune(hit: SignalHit, mode: RadioMode): Long {
        val resolution = if (mode == RadioMode.WFM) 1_000L else 100L
        return (hit.frequency.toDouble() / resolution).roundToLong()
            .times(resolution).coerceIn(MIN_FREQUENCY, MAX_FREQUENCY)
    }
}

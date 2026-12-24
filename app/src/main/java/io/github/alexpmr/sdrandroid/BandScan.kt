package io.github.alexpmr.sdrandroid

import kotlin.math.abs
import kotlin.math.ceil

internal data class ScanHit(val frequency: Long, val levelDb: Float)

/**
 * Varre uma faixa pelo espectro, um trecho da largura da captura de cada vez, como o scanner do app para PC.
 * Com [stopOnSignal], para em cada sinal e segue quando ele some.
 */
internal class BandScan(
    val range: LongRange,
    private val rate: Int,
    start: Long,
    private val step: Long,
    private val bandwidth: Int,
    var stopOnSignal: Boolean,
    private val place: (SignalHit) -> Long
) {
    sealed interface Action {
        /** Recebe outro trecho da faixa. */
        data class Move(val center: Long) : Action
        /** Sintoniza um sinal encontrado. */
        data class Listen(val frequency: Long) : Action
    }

    private val usable = (rate * 0.8).toLong()
    private val centers: List<Long> = (range.last - range.first).let { span ->
        // O pico de DC do dongle fica no centro da captura; numa faixa estreita, ele vai para fora dela.
        if (span + GUARD <= usable / 2) listOf(range.last + GUARD)
        else if (span <= usable) listOf(range.first + span / 2)
        else List(ceil(span.toDouble() / usable).toInt().coerceAtLeast(1)) { range.first + usable / 2 + it * usable }
    }
    private var segment = centers.indices.minBy { abs(centers[it] - start) }
    private var position = Long.MIN_VALUE
    private var target = 0L
    private var requestedAt = 0L
    private var lines = 0
    private var strongest: FloatArray? = null
    private var lastActive = 0L
    private val found = sortedMapOf<Long, Float>()

    val hits: List<ScanHit> get() = found.map { ScanHit(it.key, it.value) }
    val segments get() = centers.size
    var sweeps = 0
        private set
    var listening: Long? = null
        private set
    val current get() = segment + 1

    fun begin(now: Long): Action = moveTo(segment, now)

    /** Segue para o próximo sinal sem esperar que o atual termine. */
    fun skip(now: Long): Action {
        listening = null
        return moveTo(segment, now)
    }

    fun feed(frame: RadioFrame, now: Long): Action? {
        listening?.let { frequency ->
            if (isActive(frame, frequency)) lastActive = now
            return if (now - lastActive > RESUME_MS) skip(now) else null
        }
        if (frame.center != target) {
            return if (now - requestedAt > RETRY_MS) moveTo(segment, now) else null
        }
        // O primeiro quadro de cada trecho ainda pode trazer IQ do trecho anterior.
        if (++lines == 1 && centers.size > 1) return null
        val held = strongest
        if (held == null || held.size != frame.spectrum.size) strongest = frame.spectrum.copyOf()
        else for (bin in held.indices) held[bin] = maxOf(held[bin], frame.spectrum[bin])
        if (lines < DWELL_FRAMES) return null
        return finish(frame.copy(spectrum = checkNotNull(strongest)), now)
    }

    private fun finish(frame: RadioFrame, now: Long): Action {
        val margin = rate * 0.42
        val window = SpectrumWindow(
            maxOf(range.first - bandwidth / 2.0, frame.center - margin),
            minOf(range.last + bandwidth / 2.0, frame.center + margin)
        )
        val signals = SpectrumScanner.find(frame, window, bandwidth, SpectrumScanner.RADIO_SNR)
            .map { place(it) to it.levelDb }
            .filter { it.first in range }
            .sortedBy { it.first }
        for ((frequency, level) in signals) remember(frequency, level)
        if (stopOnSignal) {
            signals.firstOrNull { it.first > position }?.let { (frequency, _) ->
                position = frequency + tolerance
                listening = frequency
                lastActive = now
                return Action.Listen(frequency)
            }
        }
        position = Long.MIN_VALUE
        val next = (segment + 1) % centers.size
        if (next == 0) sweeps++
        return moveTo(next, now)
    }

    private val tolerance = maxOf(step, bandwidth / 2L)

    private fun remember(frequency: Long, level: Float) {
        val known = found.keys.filter { abs(it - frequency) <= tolerance }.minByOrNull { abs(it - frequency) }
        found[known ?: frequency] = level
    }

    private fun moveTo(index: Int, now: Long): Action.Move {
        segment = index
        // Alterna o centro para que um canal encoberto pelo pico de DC apareça na passagem seguinte.
        target = (centers[index] + if (sweeps % 2 == 0) 0 else GUARD).coerceIn(MIN_FREQUENCY, MAX_FREQUENCY)
        requestedAt = now
        lines = 0
        strongest = null
        return Action.Move(target)
    }

    private fun isActive(frame: RadioFrame, frequency: Long): Boolean {
        val window = SpectrumWindow(frame.center - rate / 2.0, frame.center + rate / 2.0)
        return SpectrumScanner.find(frame, window, bandwidth, SpectrumScanner.RADIO_SNR - 3)
            .any { abs(place(it) - frequency) <= tolerance }
    }

    private companion object {
        const val GUARD = 20_000L
        const val DWELL_FRAMES = 4
        const val RESUME_MS = 2_000L
        const val RETRY_MS = 4_000L
    }
}

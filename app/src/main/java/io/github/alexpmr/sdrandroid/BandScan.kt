package io.github.alexpmr.sdrandroid

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.log10
import kotlin.math.pow

/** Sinal encontrado, com a sintonia que o recebe. [name] identifica a memória, quando ele vem de uma. */
internal data class ScanHit(val tuning: Tuning, val levelDb: Float, val name: String? = null) {
    val frequency get() = tuning.frequency
}

/** Mede um canal no espectro em relação ao ruído da captura. */
internal class ChannelMeter(private val frame: RadioFrame) {
    /** [snrDb] é a potência média do canal sobre o ruído. [carrier] indica uma portadora sem modulação. */
    data class Reading(val snrDb: Float, val levelDb: Float, val carrier: Boolean)

    private val binHz = frame.rate.toDouble() / frame.spectrum.size
    private val low = frame.center - frame.rate / 2.0
    private val floorDb = frame.spectrum.copyOf().apply { sort() }[frame.spectrum.size / 4] + 1f

    fun read(tuning: Tuning): Reading? {
        val first = ceil((tuning.frequency + tuning.passband.first - low) / binHz).toInt()
        val last = maxOf(first, ((tuning.frequency + tuning.passband.last - low) / binHz).toInt())
        if (first < 0 || last >= frame.spectrum.size) return null
        // O pico de DC do dongle não conta como sinal do canal.
        val bins = (first..last).filter { abs(low + it * binHz - frame.center) > DC_GUARD }.ifEmpty { return null }
        val floor = linear(floorDb)
        val powers = bins.map { linear(frame.spectrum[it]) }
        val peak = bins[powers.indices.maxBy { powers[it] }]
        val signal = powers.sumOf { maxOf(0.0, it - floor) }
        val reach = maxOf(2.0, CARRIER_REACH / binHz)
        val central = bins.indices.filter { abs(bins[it] - peak) <= reach }.sumOf { maxOf(0.0, powers[it] - floor) }
        val mean = powers.average()
        return Reading((10 * log10(mean / floor)).toFloat(), (10 * log10(powers.sum())).toFloat(), central > 0.9 * signal)
    }

    private fun linear(db: Float) = 10.0.pow(db / 10.0)

    private companion object {
        const val DC_GUARD = 1_500
        const val CARRIER_REACH = 700
    }
}

/**
 * Varre trechos do espectro, cada um da largura da captura. Com [stopOnSignal], para em cada sinal e
 * segue quando ele some.
 */
internal class BandScan private constructor(
    /** O que está sendo varrido, para mostrar ao operador. */
    val subject: String,
    private val centers: List<Long>,
    start: Long,
    var stopOnSignal: Boolean,
    /** Numa faixa, as portadoras fixas do próprio dongle são aprendidas na primeira passagem. */
    private val learnsCarriers: Boolean,
    private val tolerance: Long,
    private val detect: (RadioFrame) -> List<ScanHit>,
    private val isActive: (RadioFrame, ScanHit) -> Boolean
) {
    sealed interface Action {
        /** Recebe outro trecho. */
        data class Move(val center: Long) : Action
        /** Sintoniza um sinal encontrado. */
        data class Listen(val hit: ScanHit) : Action
    }

    private var segment = centers.indices.minBy { abs(centers[it] - start) }
    private var position = Long.MIN_VALUE
    private var target = 0L
    private var requestedAt = 0L
    private var lines = 0
    private var strongest: FloatArray? = null
    private var lastActive = 0L
    private var lastModulated = 0L
    private val found = sortedMapOf<Long, ScanHit>()
    /** Portadoras fixas e quantas passagens seguidas cada uma faltou. */
    private val carriers = mutableMapOf<Long, Int>()
    private val visited = mutableSetOf<Int>()
    private val ignored = mutableSetOf<Long>()

    val hits: List<ScanHit> get() = found.values.toList()
    val segments get() = centers.size
    var sweeps = 0
        private set
    var listening: ScanHit? = null
        private set

    fun begin(now: Long): Action = moveTo(segment, now)

    /** Segue para o próximo sinal sem esperar que o atual termine. */
    fun skip(now: Long): Action {
        listening = null
        return moveTo(segment, now)
    }

    /** Não para mais no sinal atual nesta varredura. */
    fun ignore(now: Long): Action? {
        ignored += listening?.frequency ?: return null
        return skip(now)
    }

    fun feed(frame: RadioFrame, now: Long): Action? {
        listening?.let { hit -> return listen(hit, frame, now) }
        if (frame.center != target) return if (now - requestedAt > RETRY_MS) moveTo(segment, now) else null
        // O primeiro quadro de cada trecho ainda pode trazer IQ do trecho anterior.
        if (++lines == 1 && centers.size > 1) return null
        val held = strongest
        if (held == null || held.size != frame.spectrum.size) strongest = frame.spectrum.copyOf()
        else for (bin in held.indices) held[bin] = maxOf(held[bin], frame.spectrum[bin])
        if (lines < DWELL_FRAMES) return null
        return finish(frame.copy(spectrum = checkNotNull(strongest)), now)
    }

    private fun listen(hit: ScanHit, frame: RadioFrame, now: Long): Action? {
        if (isActive(frame, hit)) lastActive = now
        if (now - lastActive > RESUME_MS) return skip(now)
        if (!isCarrier(frame, hit)) lastModulated = now
        // Uma portadora sem modulação por tanto tempo é interferência, e prenderia a varredura.
        if (now - lastModulated > CARRIER_MS) {
            carriers[hit.frequency] = 0
            return skip(now)
        }
        return null
    }

    private fun finish(frame: RadioFrame, now: Long): Action {
        val signals = detect(frame).sortedBy { it.frequency }
        // Perto do centro e das bordas da captura, uma portadora pode sumir sem ter saído do ar.
        val seen = DC_REACH..(frame.rate * 0.38).toLong()
        for (known in carriers.keys.filter { abs(it - frame.center) in seen }) {
            carriers[known] = if (signals.any { near(it.frequency, known) }) 0 else carriers.getValue(known) + 1
        }
        carriers.values.removeAll { it >= MISSES }
        for (hit in signals) {
            remember(hit)
            if (learnsCarriers && segment !in visited && isCarrier(frame, hit)) carriers[hit.frequency] = 0
        }
        if (stopOnSignal) {
            val next = signals.firstOrNull { hit ->
                hit.frequency > position && ignored.none { near(it, hit.frequency) } &&
                    (carriers.keys.none { near(it, hit.frequency) } || !isCarrier(frame, hit))
            }
            if (next != null) {
                position = next.frequency + tolerance
                listening = next
                lastActive = now
                lastModulated = now
                return Action.Listen(next)
            }
        }
        position = Long.MIN_VALUE
        visited += segment
        val next = (segment + 1) % centers.size
        if (next == 0) sweeps++
        return moveTo(next, now)
    }

    /** Só faz diferença em FM: em SSB, CW e AM um tom parado também é sinal. */
    private fun isCarrier(frame: RadioFrame, hit: ScanHit): Boolean =
        (hit.tuning.mode == RadioMode.NFM || hit.tuning.mode == RadioMode.WFM) &&
            ChannelMeter(frame).read(hit.tuning)?.carrier == true

    private fun near(a: Long, b: Long) = abs(a - b) <= tolerance

    private fun remember(hit: ScanHit) {
        val known = found.keys.filter { near(it, hit.frequency) }.minByOrNull { abs(it - hit.frequency) }
        found[known ?: hit.frequency] = if (known == null) hit else hit.copy(tuning = hit.tuning.copy(frequency = known))
    }

    private fun moveTo(index: Int, now: Long): Action.Move {
        segment = index
        // Alterna o centro para que um canal encoberto pelo pico de DC apareça na passagem seguinte.
        val shift = if (learnsCarriers && sweeps % 2 == 1) GUARD else 0
        target = (centers[index] + shift).coerceIn(MIN_FREQUENCY, MAX_FREQUENCY)
        requestedAt = now
        lines = 0
        strongest = null
        return Action.Move(target)
    }

    companion object {
        private const val GUARD = 20_000L
        private const val DWELL_FRAMES = 4
        private const val RESUME_MS = 2_000L
        private const val RETRY_MS = 4_000L
        private const val CARRIER_MS = 10_000L
        private const val DC_REACH = 8_000L
        private const val MISSES = 3
        private const val CHANNEL_SNR = 6f
        private const val HYSTERESIS = 2f

        /** Todos os sinais de uma faixa, no modo e na largura de [tuning]. */
        fun range(range: LongRange, rate: Int, start: Long, tuning: Tuning, stopOnSignal: Boolean): BandScan {
            val usable = (rate * 0.8).toLong()
            val span = range.last - range.first
            val centers = when {
                // O pico de DC do dongle fica no centro da captura; numa faixa estreita, ele vai para fora dela.
                span + GUARD <= usable / 2 -> listOf(range.last + GUARD)
                span <= usable -> listOf(range.first + span / 2)
                else -> List(ceil(span.toDouble() / usable).toInt()) { range.first + usable / 2 + it * usable }
            }
            val step = defaultStep(tuning.copy(frequency = range.first + span / 2))
            val tolerance = maxOf(step, tuning.width / 2L)
            fun find(frame: RadioFrame, snr: Float): List<ScanHit> {
                val margin = rate * 0.42
                val window = SpectrumWindow(
                    maxOf(range.first - tuning.width / 2.0, frame.center - margin),
                    minOf(range.last + tuning.width / 2.0, frame.center + margin)
                )
                if (window.width <= 0) return emptyList()
                return SpectrumScanner.find(frame, window, tuning.width, snr)
                    .map { ScanHit(tuning.copy(frequency = SpectrumScanner.place(it, tuning.copy(frequency = it.frequency))), it.levelDb) }
                    .filter { it.frequency in range }
            }
            return BandScan(
                "${mhz(range.first, 3)} a ${mhz(range.last, 3)} MHz", centers, start, stopOnSignal, true, tolerance,
                { find(it, SpectrumScanner.RADIO_SNR) }
            ) { frame, hit ->
                (ChannelMeter(frame).read(hit.tuning)?.snrDb ?: 0f) >= CHANNEL_SNR - HYSTERESIS ||
                    find(frame, SpectrumScanner.RADIO_SNR - 2).any { abs(it.frequency - hit.frequency) <= tolerance }
            }
        }

        /** Só os canais de uma lista, cada um no seu modo. Canais próximos são recebidos de uma vez. */
        fun channels(subject: String, list: List<ScanHit>, rate: Int, start: Long, stopOnSignal: Boolean): BandScan {
            val usable = (rate * 0.8).toLong()
            val groups = mutableListOf<MutableList<Long>>()
            for (frequency in list.map { it.frequency }.distinct().sorted()) {
                val group = groups.lastOrNull()
                if (group != null && frequency - group.first() <= usable) group += frequency
                else groups += mutableListOf(frequency)
            }
            val centers = groups.map { group ->
                val middle = (group.first() + group.last()) / 2
                (-GUARD..GUARD step 250).map { middle + it }.maxBy { center -> group.minOf { abs(it - center) } }
            }
            return BandScan(subject, centers, start, stopOnSignal, false, 100, { frame ->
                val meter = ChannelMeter(frame)
                val active = list.mapNotNull { hit ->
                    meter.read(hit.tuning)?.takeIf { it.snrDb >= CHANNEL_SNR }?.let { hit.copy(levelDb = it.levelDb) }
                }
                // Um sinal forte transborda para os canais vizinhos.
                active.filter { hit ->
                    active.none {
                        val distance = abs(it.frequency - hit.frequency)
                        val margin = if (distance <= NEIGHBOR) 0f else SPILL_DB
                        distance in 1..SPILL && it.levelDb > hit.levelDb + margin
                    }
                }
            }) { frame, hit -> (ChannelMeter(frame).read(hit.tuning)?.snrDb ?: 0f) >= CHANNEL_SNR - HYSTERESIS }
        }

        private const val NEIGHBOR = 13_000L
        private const val SPILL = 50_000L
        private const val SPILL_DB = 35f
    }
}

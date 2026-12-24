package io.github.alexpmr.sdrandroid

import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.system.measureNanoTime

private const val IQ_RATE = 240_000
private const val OFFSET = 15_000L

private fun show(value: Double) = String.format(Locale.ROOT, "%.1f", value)

/** Demodula meio segundo de IQ e devolve o áudio depois de o filtro assentar. */
private fun demodulate(mode: RadioMode, width: Int, iq: (Double) -> Pair<Double, Double>): Pair<FloatArray, ChannelDsp> {
    val dsp = ChannelDsp(IQ_RATE, OFFSET, mode, width)
    val block = IQ_RATE / 50
    val audio = FloatArray(AUDIO_RATE / 50)
    val result = FloatArray(AUDIO_RATE / 4)
    var written = 0
    for (part in 0 until 25) {
        val i = FloatArray(block)
        val q = FloatArray(block)
        for (index in 0 until block) {
            val time = (part * block + index).toDouble() / IQ_RATE
            val (a, b) = iq(time)
            val turn = 2 * PI * OFFSET * time
            i[index] = (a * cos(turn) - b * sin(turn)).toFloat()
            q[index] = (a * sin(turn) + b * cos(turn)).toFloat()
        }
        val count = dsp.process(i, q, audio)
        if (part >= 12 && written + count <= result.size) {
            audio.copyInto(result, written, 0, count)
            written += count
        }
    }
    return result.copyOf(written) to dsp
}

private fun tone(frequency: Double, amplitude: Double = 0.2): (Double) -> Pair<Double, Double> = { time ->
    amplitude * cos(2 * PI * frequency * time) to amplitude * sin(2 * PI * frequency * time)
}

private fun level(mode: RadioMode, width: Int, frequency: Double) =
    demodulate(mode, width, tone(frequency)).second.levelDb.toDouble()

private fun rms(samples: FloatArray) = sqrt(samples.sumOf { it.toDouble() * it } / samples.size)

fun main() {
    var passed = 0
    fun case(name: String, test: () -> String) {
        val result = test()
        passed++
        println("OK | sintonia | $name | $result")
    }

    case("plano de bandas") {
        for (band in BANDS) {
            check(band.range.first >= MIN_FREQUENCY && band.range.last <= MAX_FREQUENCY)
            check(band.start in band.range && bandFor(band.start) == band) { band.name }
            check(band.step in STEPS) { band.name }
            check(defaultStep(Tuning(band.start, band.mode)) == band.step)
        }
        // Uma banda dentro de outra vem antes dela, senão nunca seria escolhida.
        for ((index, band) in BANDS.withIndex()) for (later in BANDS.drop(index + 1)) {
            check(band.range.last <= later.range.first || band.range.first in later.range && band.range.last in later.range) {
                "${band.name} e ${later.name}"
            }
        }
        check(bandFor(433_920_000)?.name == "433 MHz" && bandFor(432_100_000)?.name == "70 cm" && bandFor(915_000_000)?.name == "915 MHz")
        check(BANDS.map { it.name }.distinct().size == BANDS.size)
        check(bandFor(13_000_000) == null && bandFor(145_570_000)?.name == "2 m")
        check(defaultStep(Tuning(145_570_000, RadioMode.USB)) == RadioMode.USB.step)
        "${BANDS.size} bandas em ordem, sem sobreposição ambígua, com partida e passo válidos"
    }
    case("passo de sintonia") {
        var air = 118_000_000L
        repeat(300) { air = stepFrequency(air, AIR_STEP, 1) }
        check(air == 120_500_000L) { air }
        repeat(300) { air = stepFrequency(air, AIR_STEP, -1) }
        check(air == 118_000_000L) { air }
        for (step in STEPS - AIR_STEP) {
            check(stepFrequency(stepFrequency(145_430_000, step, 1), step, -1) == 145_430_000L)
            check(stepFrequency(145_430_000, step, 1) - 145_430_000 == step)
        }
        "10 Hz a 100 kHz, e 300 passos de 8,33 kHz sem erro acumulado"
    }
    case("toque no gráfico") {
        check(snapFrequency(121_508_100.0, AIR_STEP, RadioMode.AM) == 121_508_333L)
        check(snapFrequency(27_185_200.0, 10_000, RadioMode.AM) == 27_185_000L)
        check(snapFrequency(145_431_900.0, 5_000, RadioMode.NFM) == 145_430_000L)
        check(snapFrequency(7_100_044.0, 10, RadioMode.LSB) == 7_100_040L)
        "canais da aviação e do PX alcançados pelo toque"
    }
    case("textos") {
        check(listOf(10L, 2_720L, 8_333L, 12_500L, 100_000L).map(::hertz) == listOf("10 Hz", "2,72 kHz", "8,33 kHz", "12,5 kHz", "100 kHz"))
        "Hz e kHz com vírgula decimal"
    }
    case("memórias") {
        val list = DEFAULT_MEMORIES + Memory("Rep; centro \"A\"", 146_970_000, RadioMode.NFM, 11_000) + Memory("", 7_100_000, RadioMode.LSB, 1_800)
        check(Memory.decodeAll(list.joinToString("\n") { it.encode() }) == list)
        check(Memory.decodeAll("") == emptyList<Memory>())
        for (bad in listOf("145;NFM", "x;NFM;;a", "99;NFM;;a", "145000000;FM;;a")) check(Memory.decode(bad) == null) { bad }
        check(Memory.decode("145000000;NFM;123;a")?.width == null)
        "gravação e leitura com acentos, pontuação e linhas inválidas"
    }
    case("canais FRS") {
        check(FRS_CHANNELS.size == 22 && FRS_CHANNELS.map { it.frequency }.distinct().size == 22)
        val expected = mapOf(1 to 462_562_500L, 7 to 462_712_500L, 8 to 467_562_500L, 14 to 467_712_500L, 15 to 462_550_000L, 22 to 462_725_000L)
        for ((channel, frequency) in expected) check(FRS_CHANNELS[channel - 1].frequency == frequency) { channel }
        check(FRS_CHANNELS.all { it.mode == RadioMode.NFM && it.width in RadioMode.NFM.widths })
        "22 canais em NFM nas frequências da FCC"
    }
    case("modo automático em HF") {
        fun mode(from: Long, current: RadioMode, to: Long) = modeFor(Tuning(from, current), to)
        check(mode(145_000_000, RadioMode.NFM, 7_100_000) == RadioMode.LSB)
        check(mode(7_100_000, RadioMode.LSB, 14_200_000) == RadioMode.USB)
        check(mode(14_200_000, RadioMode.USB, 3_700_000) == RadioMode.LSB)
        check(mode(7_100_000, RadioMode.USB, 7_150_000) == RadioMode.USB) { "a escolha manual vale dentro da banda" }
        check(mode(9_000_000, RadioMode.LSB, 13_000_000) == RadioMode.USB)
        check(mode(145_000_000, RadioMode.NFM, 9_700_000) == RadioMode.AM)
        check(mode(14_200_000, RadioMode.USB, 145_570_000) == RadioMode.NFM)
        check(mode(145_000_000, RadioMode.USB, 146_000_000) == RadioMode.USB)
        val forty = checkNotNull(bandFor(7_100_000))
        check(modeFor(forty, RadioMode.USB) == RadioMode.LSB && modeFor(forty, RadioMode.CW) == RadioMode.CW)
        "LSB até 10 MHz e USB acima, sem desfazer a escolha manual"
    }
    case("larguras de filtro") {
        for (mode in RadioMode.entries) {
            check(mode.defaultWidth in mode.widths && mode.passband() == mode.low..mode.high) { mode }
            for (width in mode.widths) check(mode.passband(width).let { it.last - it.first } == width) { "$mode $width" }
        }
        "${RadioMode.entries.sumOf { it.widths.size }} opções nos ${RadioMode.entries.size} modos"
    }
    for (mode in listOf(RadioMode.NFM, RadioMode.AM, RadioMode.USB, RadioMode.LSB, RadioMode.CW, RadioMode.DSB)) {
        case("filtro ${mode.label}") {
            val results = mode.widths.map { width ->
                val band = mode.passband(width)
                val center = (band.first + band.last) / 2.0
                val reference = level(mode, width, center)
                val margin = maxOf(1_300.0, width * 0.6).let { if (mode == RadioMode.CW) maxOf(width * 1.0, 100.0) else it }
                val outside = maxOf(level(mode, width, band.last + margin), level(mode, width, band.first - margin))
                val edge = minOf(level(mode, width, center + width * 0.3), level(mode, width, center - width * 0.3))
                check(edge > reference - 4) { "$mode $width: ${show(edge - reference)} dB dentro da faixa" }
                check(outside < reference - 20) { "$mode $width: só ${show(reference - outside)} dB fora da faixa" }
                "${hertz(width.toLong())}: ${show(reference - outside)} dB"
            }
            results.joinToString(", ")
        }
    }
    case("DSB em qualquer fase") {
        val strengths = (0 until 12).map { index ->
            val phase = index * PI / 12
            rms(demodulate(RadioMode.DSB, 6_000) { time ->
                val audio = 0.25 * sin(2 * PI * 900 * time)
                audio * cos(phase) to audio * sin(phase)
            }.first)
        }
        check(strengths.min() > 0.9 * strengths.max() && strengths.min() > 0.3) { strengths }
        val drift = demodulate(RadioMode.DSB, 6_000) { time ->
            val audio = 0.25 * sin(2 * PI * 900 * time)
            val phase = 2 * PI * 3 * time
            audio * cos(phase) to audio * sin(phase)
        }.first
        val blocks = drift.toList().chunked(AUDIO_RATE / 50).filter { it.size == AUDIO_RATE / 50 }.map { rms(it.toFloatArray()) }
        check(blocks.min() > 0.75 * blocks.max()) { blocks }
        val single = rms(demodulate(RadioMode.DSB, 6_000, tone(1_200.0)).first)
        check(single > 0.25) { single }
        "12 fases, portadora 3 Hz fora e sinal de uma só faixa lateral sem anular o áudio"
    }
    case("RAW") {
        val low = rms(demodulate(RadioMode.RAW, 24_000, tone(1_000.0)).first)
        val high = rms(demodulate(RadioMode.RAW, 24_000, tone(-9_000.0)).first)
        check(low > 0.25 && high > 0.2) { "$low $high" }
        "tons de 1 e 9 kHz, dos dois lados do centro"
    }
    case("ganho automático") {
        val outputs = listOf(0.004, 0.03, 0.3, 0.95).map { amplitude ->
            val gain = AutoGain()
            val samples = FloatArray(AUDIO_RATE * 3) { (amplitude * sin(2 * PI * 700 * it / AUDIO_RATE)).toFloat() }
            for (start in samples.indices step 960) {
                val block = samples.copyOfRange(start, start + 960)
                gain.process(block, 960)
                block.copyInto(samples, start)
            }
            check(samples.all { it.isFinite() && abs(it) <= 1f })
            rms(samples.copyOfRange(AUDIO_RATE * 2, samples.size))
        }
        val spread = 20 * log10(outputs.max() / outputs.min())
        check(spread < 1.5 && outputs.min() > 0.2) { outputs }
        val silence = FloatArray(960).also { AutoGain().process(it, 960) }
        check(silence.all { it == 0f })
        check(RadioMode.entries.filterNot(AutoGain::appliesTo) == listOf(RadioMode.NFM, RadioMode.WFM))
        "entrada de -48 a 0 dBFS com ${show(spread)} dB de diferença na saída"
    }
    case("desempenho") {
        val rate = 960_000
        val i = FloatArray(rate / 50) { (0.2 * cos(2 * PI * 16_000 * it / rate)).toFloat() }
        val q = FloatArray(i.size) { (0.2 * sin(2 * PI * 16_000 * it / rate)).toFloat() }
        val audio = FloatArray(AUDIO_RATE / 50)
        val times = listOf(RadioMode.USB, RadioMode.CW, RadioMode.DSB, RadioMode.RAW).map { mode ->
            val dsp = ChannelDsp(rate, 15_000, mode, mode.widths.first())
            repeat(50) { dsp.process(i, q, audio) }
            val seconds = measureNanoTime { repeat(100) { dsp.process(i, q, audio) } } / 1e9
            check(seconds < 1.0) { "$mode: 2 s de IQ em $seconds s" }
            "${mode.label} ${show(2 / seconds)}×"
        }
        times.joinToString(", ") + " o tempo real a 960 kS/s"
    }
    println("$passed cenários de sintonia aprovados")
}

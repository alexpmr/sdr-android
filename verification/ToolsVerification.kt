package io.github.alexpmr.sdrandroid

import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

private var passed = 0

private fun case(name: String, test: () -> String) {
    val detail = try {
        test()
    } catch (error: Throwable) {
        throw AssertionError("FALHA | $name | ${error.message}", error)
    }
    passed++
    println("OK | $name | $detail")
}

private fun tone(frequency: Double, amplitude: Double, seconds: Double, rate: Int = AUDIO_RATE) =
    FloatArray((seconds * rate).toInt()) { (amplitude * sin(2 * PI * frequency * it / rate)).toFloat() }

private fun mix(vararg parts: FloatArray) = FloatArray(parts.maxOf { it.size }) { index ->
    parts.sumOf { (it.getOrNull(index) ?: 0f).toDouble() }.toFloat()
}

private fun noise(amplitude: Double, seconds: Double, seed: Long = 7): FloatArray {
    val random = Random(seed)
    return FloatArray((seconds * AUDIO_RATE).toInt()) { (random.nextGaussian() * amplitude).toFloat() }
}

private fun blocks(samples: FloatArray, size: Int = AUDIO_RATE / 50, action: (FloatArray, Int) -> Unit) {
    for (start in samples.indices step size) {
        val end = minOf(start + size, samples.size)
        action(samples.copyOfRange(start, end), end - start)
    }
}

private fun level(samples: FloatArray, frequency: Double, from: Int = samples.size / 2): Double {
    var i = 0.0
    var q = 0.0
    for (index in from until samples.size) {
        i += samples[index] * cos(2 * PI * frequency * index / AUDIO_RATE)
        q += samples[index] * sin(2 * PI * frequency * index / AUDIO_RATE)
    }
    return 20 * log10(2 * sqrt(i * i + q * q) / (samples.size - from) + 1e-9)
}

private fun power(samples: FloatArray, from: Int): Double =
    10 * log10((from until samples.size).sumOf { samples[it].toDouble() * samples[it] } / (samples.size - from) + 1e-12)

private fun processed(samples: FloatArray, options: AudioOptions): FloatArray {
    val processor = AudioProcessor(options)
    val out = FloatArray(samples.size)
    var at = 0
    blocks(samples) { block, count ->
        processor.process(block, count)
        block.copyInto(out, at)
        at += count
    }
    return out
}

/** Passa o áudio por FM e pelo mesmo demodulador do receptor. */
private fun throughRadio(audio: FloatArray, noise: Double = 0.0, deviation: Double = 3_000.0): FloatArray {
    val rate = 240_000
    val random = Random(3)
    val dsp = ChannelDsp(rate, 15_000, RadioMode.NFM, 14_000)
    val result = ArrayList<FloatArray>()
    var phase = 0.0
    var sample = 0
    val i = FloatArray(rate / 50)
    val q = FloatArray(rate / 50)
    val block = FloatArray(AUDIO_RATE / 50)
    while (sample < audio.size * 5) {
        for (index in i.indices) {
            phase += 2 * PI * (15_000 + deviation * (audio.getOrNull(sample++ / 5) ?: 0f)) / rate
            i[index] = (0.3 * cos(phase) + noise * random.nextGaussian()).toFloat()
            q[index] = (0.3 * sin(phase) + noise * random.nextGaussian()).toFloat()
        }
        result += block.copyOf(dsp.process(i, q, block))
    }
    return FloatArray(result.sumOf { it.size }).also { all ->
        var at = 0
        for (part in result) {
            part.copyInto(all, at)
            at += part.size
        }
    }
}

private val POSITION = Ax25Frame("PT2VHF-9", "APRS", listOf("WIDE1-1", "WIDE2-1"), "!1547.50S/04752.90W>088/036Teste do app/A=003800")

private fun packets(audio: FloatArray): List<Ax25Frame> {
    val found = mutableListOf<Ax25Frame>()
    val decoder = AprsDecoder(AUDIO_RATE) { found += it }
    blocks(audio, action = decoder::accept)
    return found
}

private fun checkAprs(): String {
    check(packets(mix(FloatArray(9_000) + afskAudio(POSITION))) == listOf(POSITION))
    val quiet = FloatArray(12_000)
    val radio = throughRadio(quiet + afskAudio(POSITION) + quiet, noise = 0.03)
    check(packets(radio) == listOf(POSITION)) { "não decodificou depois do demodulador FM" }
    val damaged = afskAudio(POSITION).also { it.fill(0f, it.size / 2, it.size / 2 + 400) }
    check(packets(damaged).isEmpty()) { "aceitou quadro corrompido" }
    val second = POSITION.copy(info = ">Segundo pacote")
    check(packets(afskAudio(POSITION) + afskAudio(second)) == listOf(POSITION, second))
    // Mesmo áudio com clock do transmissor 0,5% rápido.
    val source = afskAudio(POSITION)
    val fast = FloatArray((source.size / 1.005).toInt()) { source[(it * 1.005).toInt()] }
    check(packets(quiet + fast) == listOf(POSITION)) { "não tolerou 0,5% de diferença no relógio" }
    check(packets(noise(0.3, 20.0)).isEmpty()) { "decodificou ruído" }
    return "direto, pelo demodulador FM com ruído, dois seguidos e relógio 0,5% fora; quadro corrompido e ruído recusados"
}

private fun checkReports(): String {
    val plain = AprsReport.of(POSITION)
    check(abs(plain.latitude!! + 15.791667) < 1e-5 && abs(plain.longitude!! + 47.881667) < 1e-5)
    check(plain.course == 88 && plain.speedKmh == 67 && plain.altitude == 1_158 && plain.text == "Teste do app") { "$plain" }
    fun of(info: String, destination: String = "APRS") = AprsReport.of(Ax25Frame("PT2AA", destination, emptyList(), info))
    // Exemplos da especificação APRS 1.0.1: compactada e com data.
    val compressed = of("=/5L!!<*e7>7P[")
    check(abs(compressed.latitude!! - 49.5) < 1e-3 && abs(compressed.longitude!! + 72.75) < 1e-3) { "$compressed" }
    check(compressed.course == 88 && compressed.speedKmh == 67) { "$compressed" }
    val timed = of("@092345z4903.50N/07201.75W>Texto")
    check(abs(timed.latitude!! - 49.058333) < 1e-5 && timed.text == "Texto")
    // Mic-E da especificação: destino S32U6T, 33°25,64'N 12°07,74'O, 20 nós, 251°.
    val micE = of("`(_f" + "n" + "\"Oj/", "S32U6T")
    check(abs(micE.latitude!! - 33.427333) < 1e-4 && abs(micE.longitude!! + 12.129) < 1e-3) { "$micE" }
    check(micE.speedKmh == 37 && micE.course == 251) { "$micE" }
    check(of(":PT2VHF   :Bom dia{12").text == "Para PT2VHF: Bom dia")
    check(of(">No ar").describe() == "No ar")
    check(of(";REPETID  *092345z1547.50S/04752.90WrVHF").text.startsWith("REPETID"))
    for (broken in listOf("", "!", "=/5L", "`", ":", ";", "@1")) of(broken).describe()
    return "normal, compactada, com data, Mic-E, mensagem, status e objeto; textos truncados não quebram"
}

private fun digits(audio: FloatArray): String {
    val found = StringBuilder()
    val decoder = DtmfDecoder(AUDIO_RATE) { found.append(it) }
    blocks(audio, action = decoder::accept)
    return found.toString()
}

private fun dial(keys: String, high: Double = 0.3): FloatArray = keys.fold(FloatArray(4_000)) { all, key ->
    val row = DTMF_KEYS.indexOfFirst { key in it }
    all + mix(tone(DTMF_LOW[row], 0.3, 0.1), tone(DTMF_HIGH[DTMF_KEYS[row].indexOf(key)], high, 0.1)) + FloatArray(3_840)
}

private fun checkDtmf(): String {
    val keys = "1234567890*#ABCD55"
    check(digits(dial(keys)) == keys) { digits(dial(keys)) }
    check(digits(dial(keys, high = 0.2)) == keys)
    val radio = digits(throughRadio(dial(keys), noise = 0.03))
    check(radio == keys) { "pelo demodulador: $radio" }
    check(digits(noise(0.2, 20.0)).isEmpty())
    check(digits(tone(1_209.0, 0.4, 2.0)).isEmpty()) { "um tom só virou dígito" }
    return "16 teclas e repetição, também pelo demodulador FM; ruído e tom único recusados"
}

private fun checkCtcss(): String {
    fun heard(audio: FloatArray): List<Double?> {
        val found = mutableListOf<Double?>()
        val detector = CtcssDetector(AUDIO_RATE) { found += it }
        blocks(audio, action = detector::accept)
        return found
    }
    for (frequency in CTCSS_TONES) {
        val voice = mix(noise(0.05, 1.6), tone(700.0, 0.4, 1.6), tone(frequency, 0.15, 1.6))
        check(heard(voice) == listOf<Double?>(frequency)) { "$frequency: ${heard(voice)}" }
    }
    val radio = heard(throughRadio(mix(tone(800.0, 0.6, 2.0), tone(100.0, 0.2, 2.0)), noise = 0.02))
    check(radio == listOf<Double?>(100.0)) { "pelo demodulador: $radio" }
    check(heard(tone(123.0, 0.2, 2.0) + FloatArray(AUDIO_RATE * 2)) .let { it.first() == 123.0 && it.last() == null })
    check(heard(noise(0.2, 20.0)).isEmpty()) { "subtom falso no ruído" }
    check(heard(tone(700.0, 0.5, 3.0)).isEmpty())
    return "os ${CTCSS_TONES.size} subtons sob voz e ruído, pelo demodulador FM, e o fim do subtom; ruído recusado"
}

private fun checkNotchAndEqualizer(): String {
    val signal = mix(tone(1_000.0, 0.2, 1.0), tone(1_500.0, 0.2, 1.0))
    val notched = processed(signal, AudioOptions(notch = 1_000))
    val removed = level(signal, 1_000.0) - level(notched, 1_000.0)
    val kept = level(signal, 1_500.0) - level(notched, 1_500.0)
    check(removed > 40 && kept < 1) { "removeu $removed dB, perdeu $kept dB ao lado" }
    for (preset in EqPreset.entries) for ((band, gain) in Equalizer.BANDS.zip(preset.gains)) {
        val input = tone(band.toDouble(), 0.05, 0.5)
        val change = level(processed(input, AudioOptions(equalizer = preset)), band.toDouble()) - level(input, band.toDouble())
        // Bandas vizinhas se somam; a curva precisa seguir o sentido do ajuste.
        check(change.isFinite() && (gain == 0 || abs(gain) < 3 || change * gain > 0)) { "${preset.label} $band Hz: $change dB" }
    }
    val untouched = processed(signal, AudioOptions())
    check(untouched.contentEquals(signal))
    return "tom de 1 kHz caiu ${removed.toInt()} dB sem afetar 1,5 kHz; ${EqPreset.entries.size} curvas"
}

private fun checkNoiseReduction(): String {
    val seconds = 5.0
    val hiss = noise(0.05, seconds)
    // Sílabas de 200 ms com pausas, como a fala.
    val voice = mix(tone(500.0, 0.2, seconds), tone(1_200.0, 0.12, seconds)).also {
        for (index in it.indices) if (index / 9_600 % 2 == 1) it[index] = 0f
    }
    val report = StringBuilder()
    for (option in listOf(NoiseReduction.SOFT, NoiseReduction.STRONG)) {
        val options = AudioOptions(noise = option)
        val from = AUDIO_RATE * 2
        val drop = power(hiss, from) - power(processed(hiss, options), from)
        val clean = processed(voice, options)
        val loss = power(voice, from) - power(clean, from)
        val noisy = processed(mix(voice, hiss), options)
        val speech = level(mix(voice, hiss), 500.0, from) - level(noisy, 500.0, from)
        check(drop > if (option == NoiseReduction.SOFT) 5 else 10) { "${option.label}: ruído caiu só $drop dB" }
        check(abs(loss) < 1 && abs(speech) < 2) { "${option.label}: voz mudou $loss e $speech dB" }
        check(noisy.all { it.isFinite() })
        report.append("${option.label.lowercase()} −${drop.toInt()} dB de chiado; ")
    }
    return "${report}voz preservada"
}

private fun checkCsv(): String {
    val memories = DEFAULT_MEMORIES + FRS_CHANNELS + listOf(
        Memory("Aspas \"e\", vírgula", 7_100_000, RadioMode.LSB, 2_400),
        Memory("Ampla", 98_100_000, RadioMode.WFM), Memory("DSB", 7_050_000, RadioMode.DSB, 4_000)
    )
    val text = MemoryCsv.write(memories)
    check(MemoryCsv.read(text) == memories) { "ida e volta mudou as memórias" }
    val chirp = """
        Location,Name,Frequency,Duplex,Offset,Tone,rToneFreq,cToneFreq,DtcsCode,DtcsPolarity,Mode,TStep,Skip,Comment,URCALL,RPT1CALL,RPT2CALL,DVCODE
        0,PY2KBH,146.970000,-,0.600000,Tone,88.5,88.5,023,NN,FM,5.00,,,,,,
        1,Estreita,462.562500,,0.000000,,88.5,88.5,023,NN,NFM,5.00,S,,,,,
        2,Torre,118.100000,,0.000000,,88.5,88.5,023,NN,AM,5.00,,,,,,
        3,,0.000000,,,,,,,,FM,,,,,,,
        4,Digital,145.670000,,,,,,,,DMR,,,,,,,
        5,,433.500000,,,,,,,,FM,,,Comentário,,,,
    """.trimIndent()
    val read = MemoryCsv.read("\uFEFF$chirp")
    check(read.map { it.frequency } == listOf(146_970_000L, 462_562_500L, 118_100_000L, 145_670_000L, 433_500_000L)) { "$read" }
    check(read[1].width == 11_000 && read[2].mode == RadioMode.AM && read[4].name == "Comentário")
    check(MemoryCsv.read("Name;Frequency;Mode\r\nTeste;145,43;FM\r\n").single().frequency == 145_430_000L)
    check(runCatching { MemoryCsv.read("isto não é CSV") }.isFailure && runCatching { MemoryCsv.read("") }.isFailure)
    return "${memories.size} memórias iguais na volta, arquivo do CHIRP, separador ; e linhas inválidas ignoradas"
}

private fun record(file: File, channels: Int, rate: Int, limit: Long = WavRecorder.MAX_BYTES, feed: (WavRecorder) -> Unit): String? {
    var problem: String? = "não terminou"
    val recorder = WavRecorder(RandomAccessFile(file, "rw").channel, rate, channels, limit) { problem = it }
    feed(recorder)
    recorder.close()
    recorder.join(10_000)
    return problem
}

private fun checkAudioRecording(): String {
    val file = File.createTempFile("pt2vhf", ".wav")
    try {
        val audio = tone(1_000.0, 0.5, 2.0)
        val problem = record(file, 1, AUDIO_RATE) { wav -> blocks(audio) { samples, count -> wav.write(samples, null, count) } }
        check(problem == null && file.length() == 44L + audio.size * 2) { "$problem, ${file.length()} bytes" }
        file.inputStream().use {
            val wav = SstvWav(it)
            val back = FloatArray(audio.size)
            check(wav.rate == AUDIO_RATE && wav.read(back) == audio.size)
            check(back.indices.all { index -> abs(back[index] - audio[index]) < 1e-3 })
        }
        file.delete()
        val limited = record(file, 1, AUDIO_RATE, limit = 50_000) { wav -> blocks(audio) { samples, count -> wav.write(samples, null, count) } }
        check(limited != null && file.length() in 44L..50_044L) { "limite: $limited, ${file.length()}" }
    } finally {
        file.delete()
    }
    return "cabeçalho, tamanho e amostras conferidos; limite respeitado"
}

/** Portadora 20 kHz acima do centro. */
private fun iq(rate: Int, seconds: Double): Pair<FloatArray, FloatArray> {
    val count = (rate * seconds).toInt()
    return FloatArray(count) { (0.5 * cos(2 * PI * 20_000 * it / rate)).toFloat() } to
        FloatArray(count) { (0.5 * sin(2 * PI * 20_000 * it / rate)).toFloat() }
}

private fun wavHeader(codec: Int, rate: Int, bits: Int, size: Int, channels: Int = 2) =
    ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()).putInt(size + 36).put("WAVEfmt ".toByteArray()).putInt(16)
        putShort(codec.toShort()).putShort(channels.toShort()).putInt(rate).putInt(rate * channels * bits / 8)
        putShort((channels * bits / 8).toShort()).putShort(bits.toShort()).put("data".toByteArray()).putInt(size)
    }.array()

/** Frequência e amplitude medidas depois da conversão de taxa. */
private fun carrier(source: WavIqSource, blocks: Int = 40): Pair<Double, Double> {
    source.open(source.fixedCenter)
    val i = FloatArray(source.rate / 50)
    val q = FloatArray(source.rate / 50)
    var angle = 0.0
    var amplitude = 0.0
    var count = 0
    repeat(blocks) { block ->
        source.read(i, q)
        if (block < 2) return@repeat
        for (index in 1 until i.size) {
            angle += kotlin.math.atan2(
                (q[index] * i[index - 1] - i[index] * q[index - 1]).toDouble(),
                (i[index] * i[index - 1] + q[index] * q[index - 1]).toDouble()
            )
            amplitude += sqrt((i[index] * i[index] + q[index] * q[index]).toDouble())
            count++
        }
    }
    source.close()
    return angle / count * source.rate / 2 / PI to amplitude / count
}

private fun checkIqFiles(): String {
    val file = File.createTempFile("pt2vhf", ".wav")
    try {
        for (rate in listOf(48_000, 96_000, 192_000, 240_000, 250_000, 960_000, 1_024_000, 2_048_000, 2_400_000)) {
            val (i, q) = iq(rate, 1.0)
            file.delete()
            check(record(file, 2, rate) { wav ->
                for (start in i.indices step rate / 50) {
                    val end = minOf(start + rate / 50, i.size)
                    wav.write(i.copyOfRange(start, end), q.copyOfRange(start, end), end - start)
                    Thread.sleep(2)
                }
            } == null)
            val source = WavIqSource(145_000_000, pace = false) { file.inputStream() }
            check(source.rate == 240_000 || source.rate == 960_000)
            val (frequency, amplitude) = carrier(source)
            check(abs(frequency - 20_000) < 2 && abs(amplitude - 0.5) < 0.02) { "$rate: $frequency Hz, $amplitude" }
        }
    } finally {
        file.delete()
    }
    val (i, q) = iq(240_000, 0.1)
    val bytes = ByteArray(i.size * 2) { ((if (it % 2 == 0) i[it / 2] else q[it / 2]) * 128 + 127.5f).toInt().toByte() }
    val eight = wavHeader(1, 240_000, 8, bytes.size) + bytes
    val floats = ByteBuffer.allocate(i.size * 8).order(ByteOrder.LITTLE_ENDIAN).apply {
        for (index in i.indices) putFloat(i[index]).putFloat(q[index])
    }.array()
    for (data in listOf(eight, wavHeader(3, 240_000, 32, floats.size) + floats)) {
        // Com 0,1 s de arquivo e 0,8 s lidos, também passa pelo recomeço.
        val (frequency, amplitude) = carrier(WavIqSource(145_000_000, pace = false) { ByteArrayInputStream(data) })
        check(abs(frequency - 20_000) < 20 && abs(amplitude - 0.5) < 0.02) { "$frequency Hz, $amplitude" }
    }
    fun refused(data: ByteArray) = runCatching { WavIqSource(1_000_000, false) { ByteArrayInputStream(data) } }.isFailure
    check(refused(ByteArray(0)) && refused("texto qualquer".toByteArray()))
    check(refused(wavHeader(1, 240_000, 16, 100, channels = 1)) && refused(wavHeader(1, 240_000, 24, 100)))
    val empty = WavIqSource(1_000_000, false) { ByteArrayInputStream(wavHeader(1, 240_000, 16, 0)) }
    check(runCatching { empty.read(FloatArray(100), FloatArray(100)) }.isFailure) { "arquivo sem amostras não terminou" }
    return "9 taxas de 48 kS/s a 2,4 MS/s, 8 e 16 bits e float, recomeço, e arquivos inválidos recusados"
}

/** Frequência medida, em relação ao centro, nos próximos blocos da fonte. */
private fun offset(source: WavIqSource, blocks: Int = 4): Double {
    val i = FloatArray(source.rate / 50)
    val q = FloatArray(source.rate / 50)
    var angle = 0.0
    var count = 0
    repeat(blocks) {
        source.read(i, q)
        for (index in 1 until i.size) if (abs(i[index]) + abs(q[index]) > 0.1 && abs(i[index - 1]) + abs(q[index - 1]) > 0.1) {
            angle += kotlin.math.atan2(
                (q[index] * i[index - 1] - i[index] * q[index - 1]).toDouble(),
                (i[index] * i[index - 1] + q[index] * q[index - 1]).toDouble()
            )
            count++
        }
    }
    return angle / count * source.rate / 2 / PI
}

private fun checkSession(): String {
    val file = File.createTempFile("pt2vhf", ".wav")
    try {
        for (bits in listOf(8, 16)) {
            val rate = 960_000
            val count = rate / 50
            fun tone(hz: Double) = FloatArray(count) { (0.5 * cos(2 * PI * hz * it / rate)).toFloat() } to
                FloatArray(count) { (0.5 * sin(2 * PI * hz * it / rate)).toFloat() }
            file.delete()
            var problem: String? = "não terminou"
            val recorder = WavRecorder(RandomAccessFile(file, "rw").channel, rate, 2, bits = bits) { problem = it }
            // Um segundo em cada centro, com um minuto de intervalo no relógio.
            for ((part, center) in listOf(145_000_000L, 433_000_000L).withIndex()) {
                val (i, q) = tone(if (part == 0) 20_000.0 else -50_000.0)
                repeat(50) { recorder.write(i, q, count, center, 1_790_000_000_000L + part * 60_000 + it * 20); Thread.sleep(1) }
            }
            recorder.close()
            recorder.join(10_000)
            check(problem == null && file.length() == IqSessionFormat.DATA + rate * 2L * bits / 4) { "$problem, ${file.length()}" }

            fun open(loop: Boolean) = WavIqSource(1_000_000, pace = false, loop = loop) { file.inputStream() }
            open(false).use { source ->
                source.open(source.fixedCenter)
                check(source.total == rate * 2L && source.fixedCenter == 145_000_000L)
                check(source.timeAt(rate / 2L) == 1_790_000_000_500L && source.timeAt(rate + 9_600L) == 1_790_000_060_010L)
                check(abs(offset(source) - 20_000) < 5 && !source.takeJump())
                source.seek(rate * 3L / 2)
                check(abs(offset(source) + 50_000) < 5 && source.fixedCenter == 433_000_000L)
                check(source.takeJump() && !source.takeJump())
                source.seek(0)
                check(abs(offset(source) - 20_000) < 5 && source.fixedCenter == 145_000_000L)
                // No fim, sem repetir, espera em vez de encerrar a recepção.
                source.seek(rate * 2L - 100)
                source.read(FloatArray(count), FloatArray(count))
                val waiting = Thread { runCatching { source.read(FloatArray(count), FloatArray(count)) } }.apply { start() }
                waiting.join(300)
                check(waiting.isAlive && source.paused) { "não pausou no fim" }
                source.pause(false)
                waiting.join(2_000)
                check(!waiting.isAlive && source.position in 1..200_000) { "não recomeçou: ${source.position}" }
            }
            // Um arquivo que só chega em sequência, como de um serviço de nuvem, também salta.
            WavIqSource(1_000_000, pace = false) { java.io.SequenceInputStream(file.inputStream(), ByteArrayInputStream(ByteArray(0))) }.use {
                it.seek(rate * 3L / 2)
                check(abs(offset(it) + 50_000) < 5 && it.fixedCenter == 433_000_000L)
            }
            open(true).use { source ->
                source.seek(rate * 2L - 100)
                check(source.run { read(FloatArray(count), FloatArray(count)); read(FloatArray(count), FloatArray(count)); fixedCenter } == 145_000_000L)
            }
        }
        // Acima de 4 GB o cabeçalho vira RF64.
        val frames = 1_200_000_000L
        val segments = listOf(IqSegment(0, 0, 145_000_000), IqSegment(frames - 48_000, 900_000, 146_000_000))
        val (header, tail) = IqSessionFormat.header(960_000, 16, frames, segments, "teste")
        check(tail == null && String(header.array(), 0, 4) == "RF64")
        file.delete()
        RandomAccessFile(file, "rw").use {
            it.channel.write(header)
            it.setLength(IqSessionFormat.DATA + frames * 4)
        }
        WavIqSource(1_000_000, pace = false) { file.inputStream() }.use {
            check(it.total == frames && it.timeAt(frames - 1) == 900_049L)
            it.seek(frames - 30_000)
            it.read(FloatArray(19_200), FloatArray(19_200))
            check(it.fixedCenter == 146_000_000L)
        }
        // Varredura longa: a lista que não cabe no cabeçalho vai para o fim.
        file.delete()
        val many = WavRecorder(RandomAccessFile(file, "rw").channel, 240_000, 2, bits = 8) {}
        for (index in 0 until 3_000) {
            many.write(FloatArray(48), FloatArray(48), 48, 100_000_000L + index, index * 1_000L)
            if (index % 50 == 0) Thread.sleep(5)
        }
        many.close()
        many.join(10_000)
        WavIqSource(1_000_000, pace = false) { file.inputStream() }.use {
            check(it.total == 3_000 * 48L && it.timeAt(2_999 * 48L) == 2_999_000L) { "${it.total}, ${it.timeAt(2_999 * 48L)}" }
        }
        // Trechos como o PC escreve.
        val pc = """{"format":"pt2vhf-iq-session","version":1,"app":"PC","segments":[[0,1790000000.25,145000000.0],[5000,1790000060.0,433000000.0]]}"""
        check(IqSessionFormat.segments(pc.toByteArray()) == listOf(
            IqSegment(0, 1_790_000_000_250, 145_000_000), IqSegment(5_000, 1_790_000_060_000, 433_000_000)
        ))
    } finally {
        file.delete()
    }
    return "8 e 16 bits, dois centros, horário, salto, pausa, fim, repetição, RF64 e 3.000 trechos"
}

private fun checkNames(): String {
    check(centerFromName("PT2VHF-IQ_20261225-010203_145415000Hz.wav") == 145_415_000L)
    check(centerFromName("SDRSharp_20260101_120000Z_145415000Hz_IQ.wav") == 145_415_000L)
    check(centerFromName("HDSDR_20260101_120000Z_7100kHz_RF.wav") == 7_100_000L)
    check(centerFromName("gqrx 98.1 MHz.wav") == 98_100_000L)
    check(centerFromName("gravação.wav") == null && centerFromName("5Hz.wav") == null)
    return "nomes do app, SDR#, HDSDR e em MHz"
}

private fun checkSpeed(): String {
    val audio = mix(afskAudio(POSITION), noise(0.1, 4.0)).copyOf(AUDIO_RATE * 4)
    val decoders = listOf<(FloatArray, Int) -> Unit>(
        AprsDecoder(AUDIO_RATE) {}::accept, DtmfDecoder(AUDIO_RATE) {}::accept, CtcssDetector(AUDIO_RATE) {}::accept,
        AudioProcessor(AudioOptions(NoiseReduction.STRONG, 1_000, EqPreset.VOICE))::process
    )
    repeat(3) { blocks(audio) { samples, count -> for (decoder in decoders) decoder(samples, count) } }
    val start = System.nanoTime()
    blocks(audio) { samples, count -> for (decoder in decoders) decoder(samples, count) }
    val load = (System.nanoTime() - start) / 4e9 * 100
    check(load < 25) { "$load% de um núcleo" }
    return String.format(java.util.Locale.ROOT, "tudo ligado usa %.1f%% de um núcleo", load)
}

fun main() {
    case("APRS", ::checkAprs)
    case("Conteúdo APRS", ::checkReports)
    case("DTMF", ::checkDtmf)
    case("CTCSS", ::checkCtcss)
    case("Notch e equalizador", ::checkNotchAndEqualizer)
    case("Redução de ruído", ::checkNoiseReduction)
    case("CSV do CHIRP", ::checkCsv)
    case("Gravação de áudio", ::checkAudioRecording)
    case("WAV IQ", ::checkIqFiles)
    case("Sessão IQ", ::checkSession)
    case("Centro pelo nome", ::checkNames)
    case("Custo", ::checkSpeed)
    println("PASSOU | $passed cenários")
}

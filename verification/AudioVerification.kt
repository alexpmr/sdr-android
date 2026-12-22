package io.github.alexpmr.sdrandroid

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import java.util.Random

private fun tone(rate: Int, count: Int, vararg parts: Pair<Double, Double>) = FloatArray(count) { index ->
    parts.sumOf { (hz, amplitude) -> amplitude * sin(2 * PI * hz * index / rate) }.toFloat()
}

private fun analyze(samples: FloatArray, rate: Int, chunk: Int = rate / 50): List<RadioFrame> {
    val analyzer = AudioAnalyzer(rate)
    val frames = mutableListOf<RadioFrame>()
    for (start in samples.indices step chunk) {
        val part = samples.copyOfRange(start, minOf(start + chunk, samples.size))
        analyzer.accept(part, part.size, frames::add)
    }
    return frames
}

private fun window(frame: RadioFrame) = SpectrumViewport().apply { setCapture(frame.center, frame.rate) }.window

private fun checkTonePosition(): String {
    var worst = 0L
    for (rate in listOf(48_000, 44_100)) {
        for (hz in listOf(50, 440, 1_200, 1_500, 7_777, 19_000)) {
            val frame = analyze(tone(rate, rate / 2, hz.toDouble() to 0.5), rate).last()
            check(frame.scale == SpectrumScale.AUDIO)
            val error = abs(AudioAnalyzer.peak(frame) - hz)
            check(error <= 3) { "$hz Hz em $rate Hz: erro de $error Hz" }
            worst = maxOf(worst, error)
        }
    }
    return "50 Hz a 19 kHz em 48 e 44,1 kHz, erro máximo de $worst Hz"
}

private fun checkLevels(): String {
    for (amplitude in listOf(1.0, 0.1, 0.01)) {
        // Frequência no centro de um ponto da FFT, sem perda de janela.
        val frame = analyze(tone(AUDIO_RATE, AUDIO_RATE / 2, 1_500.0 to amplitude), AUDIO_RATE).last()
        val expected = 20 * kotlin.math.log10(amplitude).toFloat()
        check(abs(frame.spectrum.max() - expected) < 0.15) { "Pico ${frame.spectrum.max()} para $expected dBFS" }
        check(abs(frame.levelDb - (expected - 3.01f)) < 0.1) { "RMS ${frame.levelDb}" }
    }
    return "0, -20 e -40 dBFS corretos no pico e no nível RMS"
}

private fun checkAxis(): String {
    val frame = analyze(tone(AUDIO_RATE, AUDIO_RATE / 2, 1_000.0 to 0.5), AUDIO_RATE).last()
    val view = window(frame)
    check(view.low == 0.0 && view.high == 24_000.0 && frame.spectrum.size % 512 == 0)
    check(SpectrumScale.AUDIO.label(12_345) == "12.345 Hz")
    check(SpectrumScale.RF.label(145_430_000) == "145,430000 MHz")
    return "0 a 24.000 Hz, unidade em Hz no áudio e MHz no rádio"
}

private fun checkScanner(): String {
    val random = Random(7)
    val samples = tone(AUDIO_RATE, AUDIO_RATE, 700.0 to 0.2, 900.0 to 0.1, 2_300.0 to 0.05)
    for (index in samples.indices) samples[index] += (random.nextGaussian() * 0.0005).toFloat()
    val frame = analyze(samples, AUDIO_RATE).last()
    val hits = SpectrumScanner.find(frame, window(frame), 60)
    check(hits.size == 3) { "Tons encontrados: $hits" }
    for ((hit, hz) in hits.zip(listOf(700, 900, 2_300))) check(abs(hit.frequency - hz) <= 6) { "$hit para $hz" }
    return "700, 900 e 2.300 Hz separados do ruído, do mais forte ao mais fraco"
}

private fun checkNoiseOnly(): String {
    val random = Random(11)
    val noise = FloatArray(AUDIO_RATE * 4) { (random.nextGaussian() * 0.01).toFloat() }
    val frames = analyze(noise, AUDIO_RATE)
    val found = frames.drop(2).sumOf { SpectrumScanner.find(it, window(it), 60).size }
    check(found == 0) { "$found falsos sinais" }
    return "${frames.size} quadros de ruído branco sem falso sinal"
}

private fun checkChunks(): String {
    val samples = tone(AUDIO_RATE, AUDIO_RATE * 2, 1_234.0 to 0.4, 5_000.0 to 0.1)
    val whole = analyze(samples, AUDIO_RATE, samples.size)
    check(whole.size == 2 * AudioAnalyzer.FRAMES_PER_SECOND)
    for (chunk in listOf(1, 137, 960, 4_801)) {
        val split = analyze(samples, AUDIO_RATE, chunk)
        check(split.size == whole.size && split.indices.all { split[it].spectrum.contentEquals(whole[it].spectrum) })
    }
    return "${whole.size} quadros idênticos com blocos de 1 a 4.801 amostras"
}

private fun checkMuted(): String {
    val analyzer = AudioAnalyzer(AUDIO_RATE)
    val zeros = FloatArray(AUDIO_RATE)
    repeat(2) { analyzer.accept(zeros, zeros.size) {} }
    check(!analyzer.muted)
    repeat(5) { analyzer.accept(zeros, zeros.size) { frame -> check(frame.spectrum.all(Float::isFinite)) } }
    check(analyzer.muted)
    analyzer.accept(floatArrayOf(1 / 32768f), 1) {}
    check(!analyzer.muted)
    return "aviso após 3 s só de zeros e retirado na primeira amostra"
}

private fun checkOverload(): String {
    val square = FloatArray(AUDIO_RATE) { if (it / 24 % 2 == 0) 1f else -1f }
    val frame = analyze(square, AUDIO_RATE).last()
    check(frame.spectrum.all(Float::isFinite) && abs(frame.levelDb) < 0.01 && AudioAnalyzer.peak(frame) == 1_000L)
    return "onda quadrada em fundo de escala, fundamental em 1.000 Hz"
}

private fun checkDefaultSource(): String {
    val server = Endpoint("192.168.0.10", 1234)
    check(chooseSource(null, null, false) == SourceKind.MICROPHONE)
    check(chooseSource(null, null, true) == SourceKind.USB)
    check(chooseSource(null, server, false) == SourceKind.RTL_TCP)
    check(chooseSource(null, server, true) == SourceKind.USB)
    for (saved in listOf(SourceKind.MICROPHONE, SourceKind.SIMULATOR, SourceKind.RTL_TCP)) {
        for (sdr in listOf(false, true)) check(chooseSource(saved, server, sdr) == saved)
    }
    check(chooseSource(SourceKind.USB, null, true) == SourceKind.USB)
    check(chooseSource(SourceKind.USB, null, false) == SourceKind.MICROPHONE)
    check(chooseSource(SourceKind.USB, server, false) == SourceKind.RTL_TCP)
    check(chooseSource(SourceKind.RTL_TCP, null, false) == SourceKind.MICROPHONE)
    check(chooseSource(SourceKind.SIMULATOR, null, true) == SourceKind.SIMULATOR)
    return "microfone sem SDR conectado nem rtl_tcp, mesmo com o USB salvo da última vez"
}

private fun checkInput(): String {
    check(parseAudioHz("1000") == 1_000L && parseAudioHz(" 1.500 ") == 1_500L)
    check(parseAudioHz("0") == 0L && parseAudioHz("24000") == 24_000L)
    for (bad in listOf("", "24001", "-5", "1,5", "abc")) check(parseAudioHz(bad) == null) { bad }
    return "limites de 0 a 24.000 Hz"
}

private fun checkThroughput(): String {
    val seconds = 60
    val samples = tone(AUDIO_RATE, AUDIO_RATE * seconds, 1_900.0 to 0.3)
    val started = System.nanoTime()
    val frames = analyze(samples, AUDIO_RATE)
    val elapsed = (System.nanoTime() - started) / 1e9
    check(frames.size == seconds * AudioAnalyzer.FRAMES_PER_SECOND && elapsed < seconds / 10.0)
    return "$seconds s de áudio em ${"%.2f".format(elapsed)} s"
}

fun main(args: Array<String>) {
    val cases = listOf(
        "posição do tom" to ::checkTonePosition,
        "níveis" to ::checkLevels,
        "eixo e unidades" to ::checkAxis,
        "scanner de tons" to ::checkScanner,
        "ruído sem tom" to ::checkNoiseOnly,
        "tamanho dos blocos" to ::checkChunks,
        "microfone bloqueado" to ::checkMuted,
        "áudio saturado" to ::checkOverload,
        "fonte padrão" to ::checkDefaultSource,
        "entrada em Hz" to ::checkInput,
        "desempenho" to ::checkThroughput
    )
    for ((name, test) in cases) println("OK | áudio | $name | ${test()}")
    println("${cases.size} cenários de análise de áudio aprovados.")
}

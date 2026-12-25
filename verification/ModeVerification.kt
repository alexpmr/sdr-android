package io.github.alexpmr.sdrandroid

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

private class Iq(val i: FloatArray, val q: FloatArray)

private fun signal(seconds: Double, rate: Int, offset: Double, noise: Double, seed: Long = 5, sample: (Double) -> Pair<Double, Double>): Iq {
    val random = Random(seed)
    val count = (seconds * rate).toInt()
    val i = FloatArray(count)
    val q = FloatArray(count)
    for (index in 0 until count) {
        val time = index / rate.toDouble()
        val (amplitude, phase) = sample(time)
        val angle = phase + 2 * PI * offset * time
        i[index] = (amplitude * cos(angle) + random.nextGaussian() * noise).toFloat()
        q[index] = (amplitude * sin(angle) + random.nextGaussian() * noise).toFloat()
    }
    return Iq(i, q)
}

private fun nfm(time: Double, deviation: Double = 3_000.0): Pair<Double, Double> =
    0.3 to deviation * (sin(2 * PI * 800 * time) / 800 + 0.5 * sin(2 * PI * 1_900 * time) / 1_900)

private fun wfm(time: Double): Pair<Double, Double> =
    0.3 to listOf(300, 1_200, 5_000, 9_000).sumOf { 25_000 * sin(2 * PI * it * time) / it }

private fun am(time: Double): Pair<Double, Double> =
    0.2 * (1 + 0.6 * sin(2 * PI * 700 * time) + 0.3 * sin(2 * PI * 2_300 * time)) to 0.0

private fun cw(time: Double): Pair<Double, Double> = (if (sin(2 * PI * 6 * time) > 0) 0.3 else 0.0) to 0.0

/** Voz sintética com entonação, sílabas e corte de 300 a 2.800 Hz. */
private fun voice(seconds: Double, rate: Int, offset: Double, lsb: Boolean, pitch: Double, noise: Double, seed: Long): Iq {
    val random = Random(seed)
    val count = (seconds * rate).toInt()
    val start = random.nextDouble() * 6
    val phases = DoubleArray(40) { random.nextDouble() * 6 }
    val i = FloatArray(count)
    val q = FloatArray(count)
    var phase = 0.0
    for (index in 0 until count) {
        val time = index / rate.toDouble()
        val tone = pitch * (1 + 0.18 * sin(2 * PI * 0.6 * time + start) + 0.08 * sin(2 * PI * 2.3 * time))
        phase += 2 * PI * tone / rate
        var x = 0.0
        var y = 0.0
        for (harmonic in 1 until 40) {
            val frequency = harmonic * tone
            if (frequency < 300 || frequency > 2_800) continue
            fun formant(center: Int, width: Int) = ((frequency - center) / width).let { exp(-it * it) }
            val amplitude = formant(600, 400) + 0.6 * formant(1_500, 500) + 0.3 * formant(2_400, 400)
            x += amplitude * cos(harmonic * phase + phases[harmonic])
            y += amplitude * sin(harmonic * phase + phases[harmonic])
        }
        val syllable = 0.5 + 0.5 * sin(2 * PI * 3.5 * time + start)
        val gain = 0.15 * syllable * syllable
        if (lsb) y = -y
        val c = cos(2 * PI * offset * time)
        val s = sin(2 * PI * offset * time)
        i[index] = (gain * (x * c - y * s) + random.nextGaussian() * noise).toFloat()
        q[index] = (gain * (x * s + y * c) + random.nextGaussian() * noise).toFloat()
    }
    return Iq(i, q)
}

fun main(args: Array<String>) {
    var passed = 0
    fun case(name: String, test: () -> String) {
        val started = System.nanoTime()
        val detail = try { test() } catch (error: Throwable) { throw AssertionError("FALHA | $name | ${error.message}", error) }
        passed++
        println("OK | $name | $detail | ${(System.nanoTime() - started) / 1_000_000} ms")
    }
    fun guess(iq: Iq, mode: RadioMode, offset: Double, tolerance: Double, dc: Double? = null): ModeGuess {
        val found = checkNotNull(ModeDetector.detect(iq.i, iq.q, dc)) { "nada detectado" }
        check(found.mode == mode && found.certain) { "$found" }
        check(abs(found.offset - offset) <= tolerance) { "deslocamento $found" }
        return found
    }
    val length = 2.5

    case("NFM") {
        val exact = guess(signal(length, MODE_RATE, 0.0, 0.01) { nfm(it) }, RadioMode.NFM, 0.0, 300.0)
        val shifted = guess(signal(length, MODE_RATE, 2_000.0, 0.01) { nfm(it) }, RadioMode.NFM, 2_000.0, 300.0)
        val narrow = guess(signal(length, MODE_RATE, 0.0, 0.01) { nfm(it, 1_500.0) }, RadioMode.NFM, 0.0, 300.0)
        "${exact.reason}; ${shifted.offset.toInt()} Hz; ${narrow.reason}"
    }
    case("WFM") { guess(signal(length, MODE_RATE, 0.0, 0.01) { wfm(it) }, RadioMode.WFM, 0.0, 10_000.0).reason }
    case("AM") { guess(signal(length, MODE_RATE, 400.0, 0.01) { am(it) }, RadioMode.AM, 400.0, 30.0).reason }
    case("CW") { guess(signal(length, MODE_RATE, 150.0, 0.01) { cw(it) }, RadioMode.CW, 150.0, 30.0).reason }
    case("USB e LSB pela voz") {
        val errors = mutableListOf<Double>()
        var slowest = 0L
        for ((index, test) in listOf(
            Triple(0.0, false, 120.0), Triple(250.0, false, 110.0), Triple(-180.0, false, 190.0),
            Triple(0.0, true, 130.0), Triple(-250.0, true, 115.0), Triple(140.0, true, 200.0)
        ).withIndex()) {
            val (offset, lsb, pitch) = test
            val iq = voice(length, MODE_RATE, offset, lsb, pitch, 0.01, index + 3L)
            val began = System.nanoTime()
            val found = guess(iq,
                if (lsb) RadioMode.LSB else RadioMode.USB, offset, 25.0)
            slowest = maxOf(slowest, (System.nanoTime() - began) / 1_000_000)
            errors += abs(found.offset - offset)
        }
        "6 vozes, erro de sintonia de até ${errors.max().toInt()} Hz, análise em até $slowest ms"
    }
    case("sem falso positivo") {
        repeat(6) { seed ->
            val noise = signal(length, MODE_RATE, 0.0, 0.05, seed + 1L) { 0.0 to 0.0 }
            check(ModeDetector.detect(noise.i, noise.q) == null) { "ruído $seed" }
        }
        val far = signal(length, MODE_RATE, 12_500.0, 0.01) { nfm(it) }
        check(ModeDetector.detect(far.i, far.q) == null) { "canal vizinho" }
        val carrier = signal(length, MODE_RATE, 0.0, 0.01) { 0.3 to 0.0 }
        check(ModeDetector.detect(carrier.i, carrier.q)?.certain != true) { "portadora parada" }
        val spike = signal(length, MODE_RATE, -3_000.0, 0.01) { 0.3 to 0.0 }
        check(ModeDetector.detect(spike.i, spike.q, -3_000.0) == null) { "pico de DC" }
        "ruído, canal a 12,5 kHz, portadora sem modulação e pico de DC ignorados"
    }
    case("captura a 960 kS/s") {
        // VFO 15 kHz acima do centro, onde fica o pico de DC do dongle.
        for ((mode, sample) in listOf<Pair<RadioMode, (Double) -> Pair<Double, Double>>>(
            RadioMode.NFM to { nfm(it) }, RadioMode.WFM to ::wfm, RadioMode.AM to ::am, RadioMode.CW to ::cw
        )) {
            val iq = signal(length + 0.1, 960_000, 15_000.0, 0.02, sample = sample)
            val capture = ModeCapture(960_000, 15_000, length)
            var full = false
            for (start in 0..iq.i.size - 19_200 step 19_200) {
                val i = FloatArray(19_200) { iq.i[start + it] + 0.1f }
                if (capture.add(i, iq.q.copyOfRange(start, start + 19_200))) { full = true; break }
            }
            check(full)
            guess(Iq(capture.i, capture.q), mode, 0.0, if (mode == RadioMode.WFM) 10_000.0 else 300.0, -15_000.0)
        }
        "NFM, WFM, AM e CW com pico de DC"
    }
    case("sinais do simulador") {
        for (preset in DEMO_PRESETS.filter { it.mode in setOf(RadioMode.NFM, RadioMode.WFM, RadioMode.AM, RadioMode.CW) }) {
            val source = SimulatorSource(pace = false)
            val center = captureCenter(preset.frequency)
            source.open(center)
            val capture = ModeCapture(source.rate, preset.frequency - center, length)
            val i = FloatArray(4_800)
            val q = FloatArray(4_800)
            do source.read(i, q) while (!capture.add(i, q))
            val applied = guess(Iq(capture.i, capture.q), preset.mode, 0.0, 1_500.0, (center - preset.frequency).toDouble())
                .apply(Tuning(preset.frequency, RadioMode.RAW))
            check(applied.frequency == preset.frequency && applied.mode == preset.mode) { "$applied" }
        }
        "NFM, WFM, AM e CW, sem sair do canal"
    }
    case("sintonia e filtro aplicados") {
        fun applied(mode: RadioMode, frequency: Long, offset: Double, occupied: Double) =
            ModeGuess(mode, occupied, offset, 0.8, "").apply(Tuning(frequency, RadioMode.AM)).let { it.frequency to it.width }
        fun expect(value: Pair<Long, Int>, frequency: Long, width: Int) = check(value == frequency to width) { "$value" }
        expect(applied(RadioMode.NFM, 145_570_000, 900.0, 9_500.0), 145_570_000, 11_000)
        expect(applied(RadioMode.NFM, 145_567_000, 2_900.0, 13_000.0), 145_570_000, 14_000)
        expect(applied(RadioMode.NFM, 462_562_500, 1_200.0, 40_000.0), 462_562_500, 16_000)
        expect(applied(RadioMode.USB, 14_200_000, 253.0, 2_500.0), 14_200_250, 2_720)
        expect(applied(RadioMode.CW, 7_020_000, -152.0, 100.0), 7_019_850, 500)
        expect(applied(RadioMode.AM, 121_500_000, 300.0, 6_000.0), 121_500_000, 10_000)
        expect(applied(RadioMode.WFM, 98_100_000, 8_000.0, 140_000.0), 98_100_000, 150_000)
        "canal mantido em NFM, AM e WFM; ajuste fino em SSB e CW"
    }
    println("PASSOU | $passed cenários")
}

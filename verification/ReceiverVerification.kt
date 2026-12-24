package io.github.alexpmr.sdrandroid

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.system.measureNanoTime

private fun decimals(value: Double) = String.format(Locale.ROOT, "%.3f", value)

private fun audioTone(samples: FloatArray, frequency: Double): Double {
    var i = 0.0
    var q = 0.0
    for (index in samples.indices) {
        val angle = 2 * PI * frequency * index / AUDIO_RATE
        i += samples[index] * cos(angle)
        q += samples[index] * sin(angle)
    }
    return 2 * sqrt(i * i + q * q) / samples.size
}

private fun toneIq(count: Int, rate: Int, frequency: Double, amplitude: Double = 0.3):
    Pair<FloatArray, FloatArray> {
    val step = 2 * PI * frequency / rate
    return FloatArray(count) { (amplitude * cos(step * it)).toFloat() } to
        FloatArray(count) { (amplitude * sin(step * it)).toFloat() }
}

private fun amIq(count: Int, rate: Int, offset: Int, audio: Int, start: Int = 0):
    Pair<FloatArray, FloatArray> {
    val carrier = 2 * PI * offset / rate
    val modulation = 2 * PI * audio / rate
    fun envelope(index: Int) = 0.48 * (1 + 0.62 * sin(modulation * index))
    return FloatArray(count) { (envelope(start + it) * cos(carrier * (start + it))).toFloat() } to
        FloatArray(count) { (envelope(start + it) * sin(carrier * (start + it))).toFloat() }
}

private fun checkSimulator(mode: RadioMode): String {
    val preset = DEMO_PRESETS.single { it.mode == mode }
    val expected = when (mode) {
        RadioMode.AM -> 1_000.0
        RadioMode.CW -> 750.0
        else -> 720.0
    }
    val audio = FloatArray(AUDIO_RATE)
    SimulatorSource(pace = false).use { source ->
        source.open(preset.frequency - 15_000)
        val dsp = ChannelDsp(source.rate, 15_000, mode)
        val i = FloatArray(source.rate / 50)
        val q = FloatArray(i.size)
        val block = FloatArray(AUDIO_RATE / 50)
        repeat(50) {
            source.read(i, q)
            check(dsp.process(i, q, block) == block.size)
            check(dsp.levelDb in -90f..0f)
            block.copyInto(audio, it * block.size)
        }
    }
    val strength = audioTone(audio, expected)
    check(audio.all { it.isFinite() && abs(it) <= 1 })
    check(strength > 0.045 && strength > 8 * audioTone(audio, 2_380.0))
    return "${expected.toInt()} Hz, amplitude ${decimals(strength)}"
}

private fun checkFft(rate: Int): String {
    val size = 2_048
    val expectedDb = 20 * log10(0.25)
    for (k in listOf(-137, 83)) {
        val (i, q) = toneIq(size, rate, k.toDouble() * rate / size, 0.25)
        val bins = SpectrumFft(size).measure(i, q)
        val peak = bins.indices.maxBy { bins[it] }
        check(peak == size / 2 + k)
        check(abs(bins[peak] - expectedDb) < 0.08)
    }
    return "sinais dos dois lados do centro, nível de ${decimals(expectedDb)} dBFS"
}

private fun checkSideband(mode: RadioMode): String {
    val rate = 240_000
    val offset = 19_000L
    val shift = if (mode == RadioMode.USB) 2_100 else -2_100
    fun strengthAt(difference: Int): Double {
        val (i, q) = toneIq(rate / 10, rate, (offset + difference).toDouble())
        val dsp = ChannelDsp(rate, offset, mode)
        val audio = FloatArray(AUDIO_RATE / 10)
        repeat(4) { check(dsp.process(i, q, audio) == audio.size) }
        return audioTone(audio, 2_100.0)
    }
    val useful = strengthAt(shift)
    val opposite = strengthAt(-shift)
    val rejection = 20 * log10(useful / opposite.coerceAtLeast(1e-9))
    check(useful > 0.4 && rejection > 24)
    return "${decimals(rejection)} dB de rejeição da faixa lateral oposta"
}

private fun checkContinuity(rate: Int): String {
    val size = rate / 5
    val (i, q) = amIq(size, rate, 15_000, 1_000)
    val single = FloatArray(AUDIO_RATE / 5)
    val split = FloatArray(single.size)
    val uninterrupted = ChannelDsp(rate, 15_000, RadioMode.AM)
    check(uninterrupted.process(i, q, single) == single.size)

    val streaming = ChannelDsp(rate, 15_000, RadioMode.AM)
    val blockSizes = intArrayOf(113, 317, 62, 1_207, 431)
    var sourceIndex = 0
    var resultIndex = 0
    var blockIndex = 0
    while (sourceIndex < size) {
        val end = minOf(sourceIndex + blockSizes[blockIndex++ % blockSizes.size], size)
        val chunk = FloatArray((end - sourceIndex) * AUDIO_RATE / rate + 2)
        val count = streaming.process(i.copyOfRange(sourceIndex, end), q.copyOfRange(sourceIndex, end), chunk)
        chunk.copyInto(split, resultIndex, 0, count)
        resultIndex += count
        sourceIndex = end
    }
    check(resultIndex == single.size && split.contentEquals(single))
    return "${single.size} amostras de áudio idênticas, mesmo com blocos de tamanhos diferentes"
}

private fun checkNearbyCarrier(): String {
    val rate = 960_000
    val count = rate / 50
    val (i, q) = amIq(count, rate, 15_000, 1_000)
    val (nearI, nearQ) = amIq(count, rate, 65_000, 3_500)
    for (k in i.indices) {
        i[k] += nearI[k]
        q[k] += nearQ[k]
    }
    val dsp = ChannelDsp(rate, 15_000, RadioMode.AM)
    val audio = FloatArray(AUDIO_RATE / 50)
    repeat(10) { check(dsp.process(i, q, audio) == audio.size) }
    val useful = audioTone(audio, 1_000.0)
    val nearby = audioTone(audio, 3_500.0)
    val rejection = 20 * log10(useful / nearby.coerceAtLeast(1e-9))
    check(useful > 0.3 && rejection > 25)
    return "${decimals(rejection)} dB de separação para portadora a 50 kHz do canal"
}

private fun checkThroughput(rate: Int): String {
    val seconds = 30
    val mode = if (rate == 960_000) RadioMode.AM else RadioMode.WFM
    val (i, q) = amIq(rate / 50, rate, 15_000, 1_000)
    val audio = FloatArray(AUDIO_RATE / 50)
    val dsp = ChannelDsp(rate, 15_000, mode)
    val fft = SpectrumFft()
    var samples = 0
    var spectra = 0
    val elapsed = measureNanoTime {
        repeat(seconds * 50) { block ->
            samples += dsp.process(i, q, audio)
            if (block % 4 == 0) {
                check(fft.measure(i, q).all(Float::isFinite))
                spectra++
            }
        }
    } / 1e9
    check(samples == AUDIO_RATE * seconds && spectra == 375)
    check(audio.all(Float::isFinite))
    return "${rate * seconds} amostras IQ, $samples PCM, $spectra FFT, ${decimals(elapsed)} s no PC"
}

private fun tcpFixture(serverAction: (DataInputStream, DataOutputStream) -> Unit, clientAction: (Endpoint) -> Unit) {
    ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
        server.soTimeout = 4_000
        val serverError = AtomicReference<Throwable?>()
        val fixture = thread(isDaemon = true) {
            runCatching {
                server.accept().use { socket ->
                    socket.soTimeout = 4_000
                    serverAction(DataInputStream(socket.getInputStream()), DataOutputStream(socket.getOutputStream()))
                }
            }.onFailure { serverError.set(it) }
        }
        clientAction(Endpoint("127.0.0.1", server.localPort))
        fixture.join(4_500)
        check(!fixture.isAlive && serverError.get() == null) { "Servidor de teste: ${serverError.get()}" }
    }
}

private fun header(out: DataOutputStream) {
    out.writeShort(0x5254)
    out.flush()
    Thread.sleep(10)
    out.writeShort(0x4c30)
    out.writeInt(5)
    out.writeInt(28)
    out.flush()
}

private fun commands(input: DataInputStream, count: Int) =
    List(count) { input.readUnsignedByte() to input.readInt() }

private fun iqBytes(i: FloatArray, q: FloatArray): ByteArray {
    val bytes = ByteArray(i.size * 2)
    fun u8(value: Float) = (value * 128 + 127.5f).toInt().coerceIn(0, 255).toByte()
    for (k in i.indices) {
        bytes[k * 2] = u8(i[k])
        bytes[k * 2 + 1] = u8(q[k])
    }
    return bytes
}

private fun checkTcpAudio(): String {
    val rate = 960_000
    val byteBlocks = (0 until 12).map { index ->
        val (i, q) = amIq(rate / 50, rate, 15_000, 1_000, index * rate / 50)
        iqBytes(i, q)
    }
    var result = 0.0
    tcpFixture(
        serverAction = { input, output ->
            header(output)
            check(commands(input, 4) == listOf(2 to rate, 3 to 0, 1 to 145_415_000, 1 to 98_085_000))
            for (block in byteBlocks) {
                output.write(block, 0, 17)
                output.flush()
                output.write(block, 17, block.size - 17)
            }
            output.flush()
        },
        clientAction = { endpoint ->
            RtlTcpSource(endpoint).use { source ->
                source.open(145_415_000)
                source.tune(98_085_000)
                val (i, q) = Pair(FloatArray(rate / 50), FloatArray(rate / 50))
                val audio = FloatArray(AUDIO_RATE / 50)
                val dsp = ChannelDsp(rate, 15_000, RadioMode.AM)
                repeat(byteBlocks.size) {
                    source.read(i, q)
                    check(dsp.process(i, q, audio) == audio.size)
                }
                result = audioTone(audio, 1_000.0)
                check(result > 0.3)
                check(runCatching { source.read(i, q) }.exceptionOrNull() is EOFException)
            }
        }
    )
    return "áudio de 1 kHz (${decimals(result)}), fragmentação, comandos e EOF confirmados"
}

private fun checkInvalidHeader(): String {
    tcpFixture(
        serverAction = { _, output -> output.writeInt(0x46414c48); output.flush() },
        clientAction = { endpoint ->
            RtlTcpSource(endpoint).use { source ->
                val error = runCatching { source.open(100_000_000) }.exceptionOrNull()
                check(error is IOException && error.message?.contains("RTL0") == true)
            }
        }
    )
    return "cabeçalho incorreto rejeitado"
}

private fun checkReadTimeout(): String {
    val release = CountDownLatch(1)
    var elapsed = 0.0
    tcpFixture(
        serverAction = { input, output ->
            header(output)
            commands(input, 3)
            check(release.await(4, TimeUnit.SECONDS))
        },
        clientAction = { endpoint ->
            RtlTcpSource(endpoint).use { source ->
                source.open(100_000_000)
                try {
                    elapsed = measureNanoTime {
                        val error = runCatching { source.read(FloatArray(16), FloatArray(16)) }.exceptionOrNull()
                        check(error is SocketTimeoutException) { error.toString() }
                    } / 1e9
                } finally {
                    release.countDown()
                }
            }
        }
    )
    check(elapsed in 2.3..3.8)
    return "interrupção após ${decimals(elapsed)} s sem receber IQ"
}

private fun checkCancel(): String {
    tcpFixture(
        serverAction = { input, output -> header(output); commands(input, 3); check(input.read() == -1) },
        clientAction = { endpoint ->
            RtlTcpSource(endpoint).use { source ->
                source.open(100_000_000)
                val reading = CountDownLatch(1)
                val failure = AtomicReference<Throwable?>()
                val reader = thread(isDaemon = true) {
                    reading.countDown()
                    failure.set(runCatching { source.read(FloatArray(16), FloatArray(16)) }.exceptionOrNull())
                }
                check(reading.await(1, TimeUnit.SECONDS))
                Thread.sleep(40)
                source.close()
                reader.join(700)
                check(!reader.isAlive && failure.get() is IOException)
            }
        }
    )
    return "fechar o socket liberou a leitura bloqueada em menos de 700 ms"
}

private fun checkOffCenter(rate: Int, direction: Int): String {
    val offset = direction * if (rate == 240_000) 84_000 else 300_000
    val (i, q) = amIq(rate / 50, rate, offset, 1_000)
    val dsp = ChannelDsp(rate, offset.toLong(), RadioMode.AM)
    val audio = FloatArray(AUDIO_RATE / 50)
    repeat(12) { check(dsp.process(i, q, audio) == audio.size) }
    val strength = audioTone(audio, 1_000.0)
    check(strength > 0.6 && strength < 1)
    return "tom em 1.000 Hz recuperado a $offset Hz do centro de IQ"
}

private fun checkAntiAlias(rate: Int): String {
    val center = 15_000L
    val image = if (rate == 240_000) 48_000 else 240_000
    fun levelFor(offset: Long): Float {
        val (i, q) = toneIq(rate / 50, rate, offset.toDouble())
        val audio = FloatArray(AUDIO_RATE / 50)
        val dsp = ChannelDsp(rate, center, RadioMode.AM)
        repeat(10) { check(dsp.process(i, q, audio) == audio.size) }
        return dsp.levelDb
    }
    val rejection = (levelFor(center) - levelFor(center + image)).toDouble()
    check(rejection > 43)
    return "${decimals(rejection)} dB de separação entre o sinal desejado e a imagem de decimação"
}

private fun checkOverload(): String {
    val rate = 240_000
    val (i, q) = amIq(rate / 50, rate, 15_000, 1_000)
    for (k in i.indices) {
        i[k] = (i[k] * 3).coerceIn(-1f, 1f)
        q[k] = (q[k] * 3).coerceIn(-1f, 1f)
    }
    val dsp = ChannelDsp(rate, 15_000, RadioMode.AM)
    val audio = FloatArray(AUDIO_RATE / 50)
    repeat(8) { check(dsp.process(i, q, audio) == audio.size) }
    check(audio.all { it.isFinite() && it in -1f..1f })
    return "IQ saturado produziu PCM finito dentro dos limites da saída"
}

private fun checkSimulatedRetunes(): String {
    val sequence = DEMO_PRESETS + DEMO_PRESETS.reversed()
    val source = SimulatorSource(pace = false)
    source.use {
        val rate = source.rate
        val i = FloatArray(rate / 50)
        val q = FloatArray(i.size)
        val audio = FloatArray(AUDIO_RATE / 50)
        source.open(100_000_000)
        for (preset in sequence) {
            source.tune(preset.frequency - 15_000)
            val dsp = ChannelDsp(rate, 15_000, preset.mode)
            var peak = 0f
            repeat(8) {
                source.read(i, q)
                check(dsp.process(i, q, audio) == audio.size)
                check(audio.all(Float::isFinite))
                peak = maxOf(peak, audio.maxOf { abs(it) })
            }
            check(peak > 0.08f) { "Sinal ausente após sintonizar ${preset.name}" }
        }
    }
    check(runCatching { source.read(FloatArray(8), FloatArray(8)) }.exceptionOrNull() is IOException)
    return "${sequence.size} trocas de frequência e modo com áudio recuperado após cada sintonia"
}

private fun checkTruncatedIq(): String {
    tcpFixture(
        serverAction = { input, output ->
            header(output)
            check(commands(input, 3).last() == (1 to 145_415_000))
            output.write(byteArrayOf(1, 2, 3, 4, 5, 6, 7))
            output.flush()
        },
        clientAction = { endpoint ->
            RtlTcpSource(endpoint).use { source ->
                source.open(145_415_000)
                val i = FloatArray(4) { 0.25f }
                val q = FloatArray(4) { -0.25f }
                check(runCatching { source.read(i, q) }.exceptionOrNull() is EOFException)
                check(i.all { it == 0.25f } && q.all { it == -0.25f })
            }
        }
    )
    return "fim do fluxo sinalizado sem entregar um bloco IQ parcial ao DSP"
}

private fun checkRepeatedTcpSessions(): String {
    val cycles = 12
    var complete = 0
    ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
        server.soTimeout = 4_000
        val error = AtomicReference<Throwable?>()
        val fixture = thread(isDaemon = true) {
            runCatching {
                repeat(cycles) { index ->
                    server.accept().use { connection ->
                        connection.soTimeout = 4_000
                        val out = DataOutputStream(connection.getOutputStream())
                        val input = DataInputStream(connection.getInputStream())
                        header(out)
                        check(commands(input, 3).last() == (1 to (145_415_000 + index * 1_000)))
                        out.writeByte(165)
                        out.writeByte(92)
                        out.flush()
                        check(input.read() == -1)
                    }
                }
            }.onFailure(error::set)
        }
        repeat(cycles) { index ->
            RtlTcpSource(Endpoint("127.0.0.1", server.localPort)).use { source ->
                source.open(145_415_000L + index * 1_000L)
                val i = FloatArray(1)
                val q = FloatArray(1)
                source.read(i, q)
                check(abs(i[0] - 37.5f / 128) < 1e-6 && abs(q[0] + 35.5f / 128) < 1e-6)
            }
            complete++
        }
        fixture.join(5_000)
        check(!fixture.isAlive && error.get() == null) { "Falha no servidor: ${error.get()}" }
    }
    return "$complete conexões sucessivas com comandos, amostras e fechamento de cada sessão"
}

private fun checkSustainedRun(): String {
    val rate = 960_000
    val seconds = 120
    val (i, q) = amIq(rate / 50, rate, 15_000, 1_000)
    val audio = FloatArray(AUDIO_RATE / 50)
    val fft = SpectrumFft()
    var dsp = ChannelDsp(rate, 15_000, RadioMode.AM)
    var total = 0
    var spectra = 0
    val elapsed = measureNanoTime {
        repeat(seconds * 50) { block ->
            if (block > 0 && block % 1_000 == 0) {
                val mode = if ((block / 1_000) % 2 == 0) RadioMode.AM else RadioMode.NFM
                dsp = ChannelDsp(rate, 15_000, mode)
            }
            total += dsp.process(i, q, audio)
            check(audio.all { it.isFinite() && it in -1f..1f })
            if (block % 4 == 0) {
                check(fft.measure(i, q).all(Float::isFinite))
                spectra++
            }
        }
    } / 1e9
    check(total == AUDIO_RATE * seconds && spectra == 1_500)
    return "${rate * seconds} amostras IQ, $total PCM, $spectra FFT e cinco trocas de modo em ${decimals(elapsed)} s no PC"
}

private fun checkZoomAnchor(): String {
    val viewport = SpectrumViewport()
    viewport.setCapture(145_415_000, 240_000)
    val focus = 0.31
    val anchor = viewport.window.frequencyAt(focus)
    viewport.pinch(4.0, focus)
    check(abs(viewport.window.width - 60_000) < 0.01)
    check(abs(viewport.window.frequencyAt(focus) - anchor) < 0.01)
    viewport.pinch(100.0, focus)
    check(viewport.zoom == 16.0)
    viewport.reset()
    check(viewport.zoom == 1.0 && abs(viewport.window.width - 240_000) < 0.01)
    return "pinça preservou a frequência sob os dedos e o zoom ficou entre 1× e 16×"
}

private fun checkPanLimits(): String {
    val viewport = SpectrumViewport()
    viewport.setCapture(145_415_000, 240_000)
    viewport.pinch(4.0, 0.5)
    viewport.drag(-0.25)
    check(abs(viewport.window.center - 145_430_000) < 0.01)
    viewport.drag(20.0)
    check(abs(viewport.window.low - 145_295_000) < 0.01)
    viewport.drag(-20.0)
    check(abs(viewport.window.high - 145_535_000) < 0.01)
    viewport.setCapture(146_500_000, 960_000)
    check(abs(viewport.window.center - 146_500_000) < 0.01 && viewport.zoom == 4.0)
    return "arraste nos dois sentidos, bordas limitadas ao IQ e escala preservada após ressintonia"
}

private fun checkLiveSpectrumScanner(): String {
    val center = 145_415_000L
    SimulatorSource(pace = false).use { iq ->
        iq.open(center)
        val i = FloatArray(iq.rate / 50)
        val q = FloatArray(i.size)
        iq.read(i, q)
        val frame = RadioFrame(center, iq.rate, SpectrumFft().measure(i, q), -12f, true)
        val viewport = SpectrumViewport()
        viewport.setCapture(center, iq.rate)
        val wide = SpectrumScanner.find(frame, viewport.window, RadioMode.NFM)
        check(wide.any { abs(it.frequency - 145_430_000) < 1_200 })
        check(wide.any { abs(it.frequency - 145_304_280) < 800 })
        viewport.pinch(6.0, 0.56)
        val zoomed = SpectrumScanner.find(frame, viewport.window, RadioMode.NFM)
        check(zoomed.size == 1 && abs(zoomed.single().frequency - 145_430_000) < 1_200)
        return "detectou os dois sinais na captura ampla e somente o canal NFM na janela aproximada"
    }
}

private fun checkScannerSilence(): String {
    val center = 145_415_000L
    val floor = FloatArray(2_048) { -83f + (it % 7) * 0.25f }
    val frame = RadioFrame(center, 240_000, floor, -80f, false)
    val viewport = SpectrumViewport()
    viewport.setCapture(center, frame.rate)
    val hits = SpectrumScanner.find(frame, viewport.window, RadioMode.NFM)
    check(hits.isEmpty() && SpectrumScanner.choose(hits, center, viewport.window, RadioMode.NFM) == null)
    return "o piso de ruído não gerou resultados nem acionou a sintonia"
}

private fun checkAutoTune(): String {
    val window = SpectrumWindow(145_295_000.0, 145_535_000.0)
    val strongest = SignalHit(145_304_280, -12f)
    val nearby = SignalHit(145_430_082, -20f)
    val hits = listOf(strongest, nearby)
    val chosen = checkNotNull(SpectrumScanner.choose(hits, 145_425_000, window, RadioMode.NFM))
    check(chosen == nearby && SpectrumScanner.place(chosen, Tuning(145_425_000, RadioMode.NFM)) == 145_430_000L)
    check(SpectrumScanner.choose(hits, 145_500_000, window, RadioMode.NFM) == strongest)
    return "preferiu o sinal perto do VFO e escolheu o mais forte quando não havia candidato perto"
}

private fun checkFreePan(): String {
    val viewport = SpectrumViewport()
    viewport.setCapture(145_415_000, 240_000)
    viewport.pan(-0.5)
    check(viewport.overflow == 120_000.0 && viewport.wantedCenter == 145_535_000L)
    viewport.setCapture(145_415_000, 240_000, hold = true)
    check(viewport.window.center == 145_535_000.0)
    viewport.setCapture(viewport.wantedCenter, 240_000)
    check(viewport.window.center == 145_535_000.0 && viewport.overflow == 0.0)
    viewport.pan(0.5)
    viewport.setCapture(145_535_000, 240_000)
    check(viewport.window.center == 145_535_000.0)
    viewport.pinch(4.0, 0.5)
    viewport.show(145_640_000)
    check(145_640_000.0 in viewport.window.low..viewport.window.high)
    return "arraste em zoom 1× pede a faixa vizinha e a janela não salta quando ela chega"
}

private fun checkWaterfall(): String {
    val levels = WaterfallLevels(-100f, -20f)
    val colors = WaterfallHistory.colors(WaterfallPalette.GRAY, levels)
    val history = WaterfallHistory(4)
    val spectrum = FloatArray(1_000) { if (it == 700) -20f else -100f }
    history.add(spectrum, 145_000_000, 100_000)
    history.add(FloatArray(1_000) { if (it == 500) -20f else -100f }, 145_020_000, 100_000)
    val pixels = IntArray(100 * 4)
    history.paint(SpectrumWindow(144_970_000.0, 145_070_000.0), colors, 7, pixels, 100)
    val white = 0xFFFFFFFF.toInt()
    check(pixels[50] == white && pixels[150] == white) { "o sinal em 145,020 deve ficar na mesma coluna" }
    check(pixels[149] == 0xFF000000.toInt() && pixels[180] == 7 && pixels[250] == 7)
    history.add(FloatArray(500) { -100f }, 145_000_000, 100_000)
    check(history.count == 1)
    for (palette in WaterfallPalette.entries) check((0..100).all { palette.color(it / 100f) ushr 24 == 255 })
    for (brightness in 0..100 step 10) for (contrast in 0..100 step 10) {
        val value = WaterfallLevels.of(brightness, contrast)
        check(value.brightness == brightness && value.contrast == contrast && value.spanDb >= 15)
    }
    val automatic = WaterfallLevels.automatic(FloatArray(2_048) { if (it in 900..950) -30f else -90f + it % 5 })
    check(automatic.floorDb in -100f..-94f && automatic.topDb in -24f..-20f) { automatic }
    val quiet = WaterfallLevels.automatic(FloatArray(2_048) { -90f + it % 5 })
    check(quiet.spanDb >= 38f)
    return "histórico alinhado após troca de centro, ${WaterfallPalette.entries.size} paletas e ajuste automático"
}

/** Quadros como os do receptor: média de oito FFTs em quatro blocos. */
private class ScanBench(val iq: SimulatorSource, private val lag: Int = 0) {
    private val fft = SpectrumFft()
    private var center = 0L
    private var pending = 0
    private var wanted = 0L
    var now = 0L

    fun tune(value: Long) {
        wanted = value
        pending = lag
    }

    fun frame(): RadioFrame {
        if (center != wanted && pending-- <= 0) {
            center = wanted
            iq.open(center)
        }
        val i = FloatArray(iq.rate / 50)
        val q = FloatArray(i.size)
        repeat(4) {
            iq.read(i, q)
            fft.accumulate(i, q)
        }
        now += 80
        return RadioFrame(center, iq.rate, fft.average(), -40f, true)
    }
}

private fun checkBandScan(): String = SimulatorSource(pace = false).use { iq ->
    val tuning = Tuning(145_430_000, RadioMode.NFM)
    val band = checkNotNull(bandFor(tuning.frequency)).range
    fun scan(stop: Boolean, range: LongRange = band) = BandScan.range(range, iq.rate, 145_415_000, tuning, stop)
    fun near(hits: List<Long>, frequency: Long) = hits.any { abs(it - frequency) <= 5_000 }

    val listing = scan(stop = false)
    val bench = ScanBench(iq, lag = 1)
    fun obey(action: BandScan.Action?) {
        if (action is BandScan.Action.Move) bench.tune(action.center)
    }
    obey(listing.begin(0))
    while (listing.sweeps < 2) {
        obey(listing.feed(bench.frame(), bench.now))
        check(bench.now < 120_000) { "a varredura não terminou" }
    }
    val found = listing.hits.map { it.frequency }
    for (preset in DEMO_PRESETS.filter { it.frequency in band }) check(near(found, preset.frequency)) { "${preset.name}: $found" }
    check(found.all { hit -> DEMO_PRESETS.any { abs(it.frequency - hit) <= 5_000 } }) { "sinal falso em $found" }
    val duration = bench.now / 2

    val stopping = scan(stop = true)
    val stops = mutableListOf<Long>()
    obey(stopping.begin(bench.now))
    repeat(1_500) {
        when (val action = stopping.feed(bench.frame(), bench.now)) {
            is BandScan.Action.Listen -> {
                stops += action.hit.frequency
                obey(stopping.skip(bench.now))
            }
            else -> obey(action)
        }
    }
    // Os três sinais modulados, em ordem; as portadoras paradas aparecem só na lista.
    check(stops.size >= 6 && stops.zipWithNext().all { (a, b) -> a != b }) { stops }
    check(stops.toSet() == setOf(145_430_000L, 145_650_000L, 145_720_000L)) { stops }

    val silent = scan(stop = true, range = 146_000_000L..148_000_000L)
    obey(silent.begin(bench.now))
    while (silent.sweeps < 2) obey(silent.feed(bench.frame(), bench.now).also { check(it !is BandScan.Action.Listen) })
    check(silent.hits.isEmpty()) { silent.hits }

    val typed = scan(stop = true, range = 145_600_000L..145_700_000L)
    obey(typed.begin(bench.now))
    val first = generateSequence { typed.feed(bench.frame(), bench.now).also(::obey) ?: Unit }.take(60)
        .firstNotNullOf { it as? BandScan.Action.Listen }
    check(first.hit.frequency == 145_650_000L && typed.segments == 1) { first }
    "2 m em ${duration / 1000.0} s por passagem, ${found.size} sinais, paradas em ordem e nenhum sinal falso"
}

private fun checkScanResume(): String {
    val rate = 240_000
    val center = 433_920_000L
    fun frame(active: Boolean) = RadioFrame(center, rate, FloatArray(2_048) { bin ->
        if (active && abs(bin - 1_200) < 30) -40f else -90f + bin % 4
    }, -40f, true)
    val scan = BandScan.range(center - 80_000..center + 80_000, rate, center, Tuning(center, RadioMode.NFM), true)
    check(scan.begin(0) == BandScan.Action.Move(center))
    var now = 0L
    fun feed(active: Boolean): BandScan.Action? { now += 80; return scan.feed(frame(active), now) }
    val stopped = generateSequence { feed(true) ?: Unit }.take(10).first { it != Unit }
    check(stopped is BandScan.Action.Listen && abs(stopped.hit.frequency - (center + 20_600)) <= 2_500) { stopped }
    repeat(100) { check(feed(true) == null) }
    val since = now
    while (feed(false) == null) check(now - since < 5_000)
    check(now - since in 1_900..2_300 && scan.listening == null)
    return "ficou no sinal enquanto durou e seguiu ${now - since} ms depois de ele sumir"
}

private class FakeAir(val rate: Int) {
    private val random = java.util.Random(11)
    var now = 0L
    var center = 0L

    /** Cada sinal: frequência, nível de pico em dB e meia largura em Hz. */
    fun frame(vararg signals: Triple<Long, Float, Int>): RadioFrame {
        now += 80
        val size = 2_048
        val binHz = rate.toDouble() / size
        val spectrum = FloatArray(size) { bin ->
            // Média de oito FFTs de ruído.
            var power = (1..8).sumOf { -kotlin.math.ln(1 - random.nextDouble()) } / 8 * 1e-9
            val frequency = center - rate / 2.0 + bin * binHz
            for ((carrier, level, half) in signals) {
                val distance = abs(frequency - carrier)
                val density = (1..8).sumOf { -kotlin.math.ln(1 - random.nextDouble()) } / 8
                if (distance <= maxOf(half.toDouble(), binHz)) power += Math.pow(10.0, level / 10.0) * density
                // Vazamento para os canais vizinhos, 45 dB abaixo.
                else if (distance < 30_000) power += Math.pow(10.0, (level - 45) / 10.0) * density
            }
            // Pico de DC do dongle.
            if (abs(frequency - center) < 2 * binHz) power += 1e-5
            (10 * kotlin.math.log10(power)).toFloat()
        }
        return RadioFrame(center, rate, spectrum, -40f, true)
    }

    fun obey(action: BandScan.Action?) { if (action is BandScan.Action.Move) center = action.center }

    fun runUntil(scan: BandScan, limitMs: Long, vararg signals: Triple<Long, Float, Int>): ScanHit? {
        val end = now + limitMs
        while (now < end) {
            val action = scan.feed(frame(*signals), now)
            obey(action)
            if (action is BandScan.Action.Listen) return action.hit
        }
        return null
    }
}

private fun frsScan(air: FakeAir) = BandScan.channels(
    "FRS",
    FRS_CHANNELS.map { ScanHit(Tuning(it.frequency, it.mode, width = checkNotNull(it.width)), -120f, it.name) },
    air.rate, 145_000_000, true
)

private fun checkChannelScan(): String {
    val times = mutableListOf<Long>()
    for (rate in listOf(240_000, 960_000)) {
        val air = FakeAir(rate)
        val scan = frsScan(air)
        air.obey(scan.begin(air.now))
        check(air.runUntil(scan, 60_000) == null) { "$rate: parou no ruído em ${scan.listening}" }
        check(scan.hits.isEmpty() && scan.sweeps > 5)
        val sweep = 60_000L / scan.sweeps
        for (channel in FRS_CHANNELS) {
            // Voz espalhada, com só 9 dB de pico, em cada um dos 22 canais.
            val voice = Triple(channel.frequency, -81f, 3_000)
            val since = air.now
            val hit = checkNotNull(air.runUntil(scan, 15_000, voice)) { "$rate: ${channel.name} não foi encontrado" }
            check(hit.name == channel.name && hit.frequency == channel.frequency && hit.tuning.width == 11_000) { hit }
            times += air.now - since
            check(air.runUntil(scan, 5_000, voice) == null && scan.listening == hit) { "$rate: saiu de ${channel.name} com sinal" }
            check(air.runUntil(scan, 4_000) == null && scan.listening == null) { "$rate: ficou preso em ${channel.name}" }
        }
        // Um rádio ao lado, 60 dB acima do ruído, transborda para os vizinhos.
        val strong = Triple(FRS_CHANNELS[4].frequency, -30f, 4_000)
        check(air.runUntil(scan, 15_000, strong)?.name == "FRS 5")
        check(scan.ignore(air.now)!!.also(air::obey) is BandScan.Action.Move)
        check(air.runUntil(scan, 15_000, strong) == null) { "parou em ${scan.listening} depois de ignorar" }
        times += sweep
    }
    return "22 canais FRS encontrados pelo nome, com sinal fraco, em até ${times.max() / 1000.0} s; vizinhos de um sinal forte ignorados"
}

private fun checkFixedCarriers(): String {
    val air = FakeAir(960_000)
    val spur = Triple(144_000_000L, -55f, 0)
    val other = Triple(146_300_000L, -60f, 0)
    val voice = Triple(147_120_000L, -78f, 3_000)
    val band = 144_000_000L..148_000_000L
    val scan = BandScan.range(band, air.rate, 144_000_000, Tuning(145_430_000, RadioMode.NFM), true)
    air.obey(scan.begin(air.now))
    check(air.runUntil(scan, 20_000, spur, other) == null) { "parou na portadora ${scan.listening}" }
    check(scan.hits.map { it.frequency }.containsAll(listOf(144_000_000L, 146_300_000L))) { scan.hits }
    val hit = air.runUntil(scan, 15_000, spur, other, voice)
    check(hit != null && abs(hit.frequency - voice.first) <= 5_000) { "$hit" }
    check(air.runUntil(scan, 4_000, spur, other) == null)

    // Uma transmissão que aparece na mesma frequência da portadora fixa volta a parar o scanner.
    val over = Triple(146_300_000L, -58f, 3_000)
    val again = air.runUntil(scan, 15_000, spur, over)
    check(again != null && abs(again.frequency - over.first) <= 5_000) { "$again" }

    // Num canal escolhido, a portadora fixa prende a varredura só por alguns segundos.
    val frs = frsScan(air)
    air.obey(frs.begin(air.now))
    val fixed = Triple(FRS_CHANNELS[0].frequency, -60f, 0)
    check(air.runUntil(frs, 15_000, fixed)?.name == "FRS 1")
    check(air.runUntil(frs, 30_000, fixed) == null && frs.listening == null)
    val busy = Triple(FRS_CHANNELS[9].frequency, -70f, 3_000)
    check(air.runUntil(frs, 15_000, fixed, busy)?.name == "FRS 10")
    return "portadoras do dongle listadas sem prender a varredura, e voz encontrada em 147,120 MHz e FRS 10"
}

private fun checkStaleIq(): String {
    var clock = 0L
    // 1,2 s de IQ antigo na fila, entregue sem espera; depois, tempo real.
    class Backlog(override val settleBlocks: Int) : IqSource {
        override val rate = 960_000
        var queued = 60
        var reads = 0
        override fun open(center: Long) = Unit
        override fun tune(center: Long) = Unit
        override fun close() = Unit
        override fun read(i: FloatArray, q: FloatArray) {
            reads++
            if (queued > 0) { queued--; clock += 1 } else clock += 20
        }
    }
    val source = Backlog(10)
    source.discardStale(FloatArray(1), FloatArray(1), { clock }) { false }
    check(source.queued == 0 && clock in 200..400) { "$clock ms, ${source.queued} blocos antigos" }
    val immediate = Backlog(0)
    immediate.discardStale(FloatArray(1), FloatArray(1), { clock }) { false }
    check(immediate.reads == 0)
    return "1,2 s de IQ antigo descartado em $clock ms"
}

private fun checkAutoSquelch(): String {
    val results = mutableListOf<String>()
    for (rate in listOf(240_000, 960_000)) for (mode in listOf(RadioMode.NFM, RadioMode.AM, RadioMode.USB, RadioMode.CW, RadioMode.WFM)) {
        val random = java.util.Random(7)
        val dsp = ChannelDsp(rate, 15_000, mode)
        val noise = NoiseSquelch()
        val fft = SpectrumFft()
        val audio = FloatArray(AUDIO_RATE / 50)
        val middle = 15_000 + (mode.low + mode.high) / 2.0
        var phase = 0.0
        fun open(amplitude: Double, blocks: Int): Int {
            var opened = 0
            repeat(blocks) { block ->
                val i = FloatArray(rate / 50) { (random.nextGaussian() * 0.02).toFloat() }
                val q = FloatArray(i.size) { (random.nextGaussian() * 0.02).toFloat() }
                for (index in i.indices) {
                    i[index] += (amplitude * cos(phase)).toFloat()
                    q[index] += (amplitude * sin(phase)).toFloat()
                    phase += 2 * PI * middle / rate
                }
                dsp.process(i, q, audio)
                noise.threshold(rate, 2_048, mode.defaultWidth, false)?.let { if (dsp.levelDb >= it) opened++ }
                fft.accumulate(i, q)
                if (block % 4 == 3) noise.update(fft.average())
            }
            return opened
        }
        val falseOpen = open(0.0, 1_000)
        // Portadora 15 dB acima do ruído do canal.
        val signal = sqrt(2 * 0.02 * 0.02 * mode.defaultWidth / rate * 31.6)
        val opened = open(signal, 200)
        check(falseOpen <= 5) { "${mode.label} a $rate: abriu $falseOpen vezes com ruído" }
        check(opened >= 195) { "${mode.label} a $rate: abriu só $opened de 200 blocos com sinal" }
        results += "${mode.label} $falseOpen/1000"
    }
    return "fechado no ruído (${results.joinToString(", ")}) e aberto com sinal 15 dB acima"
}

private fun checkSidebandPlacement(): String {
    val usb = Tuning(14_200_000, RadioMode.USB)
    val voice = SignalHit(14_201_500, -30f, 14_200_300, 14_202_900)
    check(abs(SpectrumScanner.place(voice, usb) - 14_200_000) <= 100)
    val lower = SignalHit(7_098_500, -30f, 7_097_100, 7_099_700)
    check(abs(SpectrumScanner.place(lower, Tuning(7_100_000, RadioMode.LSB)) - 7_100_000) <= 100)
    return "portadora ao lado da voz em USB e LSB"
}

fun main(args: Array<String>) {
    require(args.all { it == "--extended" }) { "Opção aceita: --extended" }
    var passed = 0
    fun case(name: String, test: () -> String) {
        val result = test()
        passed++
        println("OK | $name | $result")
    }
    case("Entrada de frequência") {
        val valid = mapOf("145,430" to 145_430_000L, "98.1" to 98_100_000L, "0,1" to 100_000L, "2000" to 2_000_000_000L)
        for ((input, expected) in valid) check(parseFrequencyMhz(input) == expected)
        for (input in listOf("0", "0,099999", "2000,000001", "145,43,0", "PT2VHF", "")) check(parseFrequencyMhz(input) == null)
        "vírgula e ponto, limites e valores inválidos"
    }
    for (mode in DEMO_PRESETS.map { it.mode }) case("Demodulação ${mode.label}") { checkSimulator(mode) }
    for (rate in listOf(240_000, 960_000)) {
        case("FFT a $rate S/s") { checkFft(rate) }
        case("Continuidade a $rate S/s") { checkContinuity(rate) }
    }
    for (mode in listOf(RadioMode.USB, RadioMode.LSB)) case("Seletividade ${mode.label}") { checkSideband(mode) }
    case("Canal vizinho") { checkNearbyCarrier() }
    case("Sem sinal") {
        val dsp = ChannelDsp(240_000, 15_000, RadioMode.NFM)
        val audio = FloatArray(AUDIO_RATE / 50)
        val silent = FloatArray(240_000 / 50)
        check(dsp.process(silent, silent, audio) == audio.size)
        check(audio.all { it == 0f } && abs(dsp.levelDb + 120f) < 0.01f)
        "PCM silencioso e piso de −120 dBFS"
    }
    for (rate in listOf(240_000, 960_000)) case("30 s de IQ a $rate S/s") { checkThroughput(rate) }
    case("rtl_tcp de ponta a ponta no PC") { checkTcpAudio() }
    case("rtl_tcp com cabeçalho inválido") { checkInvalidHeader() }
    case("rtl_tcp sem amostras") { checkReadTimeout() }
    case("rtl_tcp cancelado durante leitura") { checkCancel() }
    case("Zoom com foco") { checkZoomAnchor() }
    case("Arraste e bordas da captura") { checkPanLimits() }
    case("Scanner no intervalo visível") { checkLiveSpectrumScanner() }
    case("Scanner sem sinal válido") { checkScannerSilence() }
    case("Seleção da auto sintonia") { checkAutoTune() }
    case("Arraste além da captura") { checkFreePan() }
    case("Waterfall") { checkWaterfall() }
    case("Varredura da banda") { checkBandScan() }
    case("Parada e retomada do scanner") { checkScanResume() }
    case("Varredura dos canais FRS") { checkChannelScan() }
    case("Portadoras fixas do dongle") { checkFixedCarriers() }
    case("IQ antigo ao trocar de trecho") { checkStaleIq() }
    case("Squelch automático") { checkAutoSquelch() }
    case("Sintonia de voz em SSB") { checkSidebandPlacement() }
    if ("--extended" in args) {
        for (rate in listOf(240_000, 960_000)) {
            for (direction in listOf(-1, 1)) {
                case("Canal afastado do centro a $rate S/s (${if (direction < 0) "-" else "+"})") {
                    checkOffCenter(rate, direction)
                }
            }
            case("Rejeição de alias a $rate S/s") { checkAntiAlias(rate) }
        }
        case("Sobrecarga de IQ") { checkOverload() }
        case("Sintonia repetida do simulador") { checkSimulatedRetunes() }
        case("rtl_tcp com bloco incompleto") { checkTruncatedIq() }
        case("Sessões TCP sucessivas") { checkRepeatedTcpSessions() }
        case("120 s de IQ com trocas de modo") { checkSustainedRun() }
    }
    println("TOTAL | $passed cenários passaram")
}

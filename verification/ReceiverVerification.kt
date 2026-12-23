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
    check(viewport.leftFraction == 0.0)
    viewport.drag(-20.0)
    check(viewport.rightFraction == 1.0)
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
    check(chosen == nearby && SpectrumScanner.tune(chosen, RadioMode.NFM) == 145_430_100L)
    check(SpectrumScanner.choose(hits, 145_500_000, window, RadioMode.NFM) == strongest)
    return "preferiu o sinal perto do VFO e escolheu o mais forte quando não havia candidato perto"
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

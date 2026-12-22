package io.github.alexpmr.sdrandroid

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

private val colors = listOf(
    intArrayOf(235, 235, 235), intArrayOf(233, 215, 36), intArrayOf(32, 210, 220),
    intArrayOf(43, 202, 38), intArrayOf(188, 43, 201), intArrayOf(220, 37, 36),
    intArrayOf(28, 48, 218), intArrayOf(23, 24, 26)
)

private class AudioFixture(
    private val rate: Int,
    private val shift: Double = 0.0,
    private val stretch: Double = 1.0,
    private val noise: Float = 0f,
    private val write: (Float) -> Unit
) {
    private val random = Random(620)
    private var duration = 0.0
    private var samples = 0
    private var phase = 0.0

    fun tone(hz: Double, ms: Double) {
        duration += ms * rate / 1000 * stretch
        val end = duration.roundToInt()
        val step = 2 * PI * (hz + shift) / rate
        while (samples < end) {
            write((sin(phase) * 0.76).toFloat() + (random.nextFloat() - 0.5f) * noise)
            phase += step
            if (phase > 2 * PI) phase -= 2 * PI
            samples++
        }
    }

    fun header(code: Int, badParity: Boolean = false) {
        tone(1900.0, 300.0)
        tone(1200.0, 10.0)
        tone(1900.0, 300.0)
        tone(1200.0, 30.0)
        for (bit in 0..6) tone(if (code and (1 shl bit) != 0) 1100.0 else 1300.0, 30.0)
        val odd = Integer.bitCount(code) % 2 != 0
        tone(if (odd xor badParity) 1100.0 else 1300.0, 30.0)
        tone(1200.0, 30.0)
    }

    fun picture(mode: SstvMode, lines: Int = mode.height) {
        header(mode.vis)
        if (mode == SstvMode.SCOTTIE_1 || mode == SstvMode.SCOTTIE_2) tone(1200.0, 9.0)
        val rowCount = if (mode == SstvMode.PD_120) lines / 2 else lines
        repeat(rowCount) { line ->
            when (mode) {
                SstvMode.ROBOT_36 -> {
                    tone(1200.0, 9.0)
                    tone(1500.0, 3.0)
                    channel(88.0, line, 0, true)
                    tone(if (line % 2 == 0) 1500.0 else 2300.0, 4.5)
                    tone(1900.0, 1.5)
                    channel(44.0, line, if (line % 2 == 0) 1 else 2, true)
                }
                SstvMode.ROBOT_72 -> {
                    tone(1200.0, 9.0)
                    tone(1500.0, 3.0)
                    channel(138.0, line, 0, true)
                    tone(1500.0, 4.5)
                    tone(1900.0, 1.5)
                    channel(69.0, line, 1, true)
                    tone(2300.0, 4.5)
                    tone(1500.0, 1.5)
                    channel(69.0, line, 2, true)
                }
                SstvMode.PD_120 -> {
                    tone(1200.0, 20.0)
                    tone(1500.0, 2.08)
                    channel(121.6, line * 2, 0, true)
                    channel(121.6, line * 2, 1, true)
                    channel(121.6, line * 2, 2, true)
                    channel(121.6, line * 2 + 1, 0, true)
                }
                SstvMode.MARTIN_1, SstvMode.MARTIN_2 -> {
                    val period = if (mode == SstvMode.MARTIN_1) 146.432 else 73.216
                    tone(1200.0, 4.862)
                    for (c in listOf(1, 2, 0)) {
                        tone(1500.0, 0.572)
                        channel(period, line, c, false)
                    }
                    tone(1500.0, 0.572)
                }
                SstvMode.SCOTTIE_1, SstvMode.SCOTTIE_2 -> {
                    val period = if (mode == SstvMode.SCOTTIE_1) 138.24 else 88.064
                    tone(1500.0, 1.5)
                    channel(period, line, 1, false)
                    tone(1500.0, 1.5)
                    channel(period, line, 2, false)
                    tone(1200.0, 9.0)
                    tone(1500.0, 1.5)
                    channel(period, line, 0, false)
                }
            }
        }
        tone(1900.0, 8.0)
    }

    private fun channel(duration: Double, row: Int, component: Int, ycc: Boolean) {
        for (column in colors.indices) {
            val (r, g, b) = expectedColor(row, column)
            val value = if (!ycc) intArrayOf(r, g, b)[component].toDouble() else when (component) {
                0 -> 16 + (65.738 * r + 129.057 * g + 25.064 * b) / 256
                1 -> 128 + (112.439 * r - 94.154 * g - 18.285 * b) / 256
                else -> 128 + (-37.945 * r - 74.494 * g + 112.439 * b) / 256
            }
            tone(1500 + value * 800 / 255, duration / colors.size)
        }
    }
}

private fun expectedColor(row: Int, column: Int): IntArray = colors[(column + (row / 32)) % colors.size]

private class Monitor(rate: Int) {
    var completed: SstvEvent.Image? = null
    var partial: SstvEvent.Image? = null
    val decoder = SstvDecoder(rate) { event ->
        if (event is SstvEvent.Image) {
            partial = event
            if (event.complete) completed = event.copy(pixels = event.pixels.copyOf())
        }
    }
    private val block = FloatArray(827)
    private var count = 0

    fun write(sample: Float) {
        block[count++] = sample
        if (count == block.size) flush()
    }

    fun flush() {
        decoder.accept(block, count)
        count = 0
    }
}

private fun checkColors(result: SstvEvent.Image, mode: SstvMode): String {
    check(result.mode == mode && result.complete && result.rows == mode.height)
    var errors = 0L
    var values = 0
    for (y in 7 until mode.height step 9) {
        for (bar in colors.indices) {
            val x = (bar * widthOfBar(mode) + widthOfBar(mode) / 2)
            val rgb = result.pixels[y * mode.width + x]
            val expected = expectedColor(y, bar)
            for (component in 0..2) {
                errors += abs(((rgb shr ((2 - component) * 8)) and 255) - expected[component])
                values++
            }
        }
    }
    val mae = errors.toDouble() / values
    check(mae < 16) { "${mode.label} com erro médio de componentes $mae" }
    return "${mode.width}×${mode.height}, erro médio por componente %.1f/255".format(mae)
}

private fun widthOfBar(mode: SstvMode) = mode.width / colors.size

private fun wavFixture(): ByteArray {
    val raw = ByteArrayOutputStream()
    val pcm = DataOutputStream(raw)
    AudioFixture(44_100) { value ->
        val sample = (value * 32767).roundToInt()
        pcm.writeByte(sample)
        pcm.writeByte(sample shr 8)
        pcm.writeByte(sample)
        pcm.writeByte(sample shr 8)
    }.picture(SstvMode.ROBOT_36)
    val output = ByteArrayOutputStream()
    DataOutputStream(output).use { wav ->
        wav.writeBytes("RIFF")
        wav.writeInt(Integer.reverseBytes(46 + raw.size()))
        wav.writeBytes("WAVE")
        wav.writeBytes("JUNK")
        wav.writeInt(Integer.reverseBytes(1))
        wav.writeByte(52)
        wav.writeByte(0)
        wav.writeBytes("fmt ")
        wav.writeInt(Integer.reverseBytes(16))
        wav.writeShort(0x0100)
        wav.writeShort(0x0200)
        wav.writeInt(Integer.reverseBytes(44_100))
        wav.writeInt(Integer.reverseBytes(176_400))
        wav.writeShort(0x0400)
        wav.writeShort(0x1000)
        wav.writeBytes("data")
        wav.writeInt(Integer.reverseBytes(raw.size()))
        raw.writeTo(wav)
    }
    return output.toByteArray()
}

private fun checkWav() {
    val wav = SstvWav(ByteArrayInputStream(wavFixture()))
    check(wav.rate == 44_100)
    val monitor = Monitor(wav.rate)
    val buffer = FloatArray(997)
    while (true) {
        val count = wav.read(buffer)
        if (count < 0) break
        monitor.decoder.accept(buffer, count)
    }
    monitor.decoder.finish()
    println("OK | WAV PCM16 estéreo 44.100 Hz | " + checkColors(checkNotNull(monitor.completed), SstvMode.ROBOT_36))
}

private fun checkSdr(): SstvEvent.Image {
    val monitor = Monitor(AUDIO_RATE)
    val channel = ChannelDsp(240_000, 15_000, RadioMode.NFM)
    val i = FloatArray(9600)
    val q = FloatArray(9600)
    val pcm = FloatArray(1920)
    var phase = 0.0
    var step = 0
    fun flush() {
        if (step == 0) return
        val count = if (step == i.size) channel.process(i, q, pcm)
        else channel.process(i.copyOf(step), q.copyOf(step), pcm)
        monitor.decoder.accept(pcm, count)
        step = 0
    }
    AudioFixture(AUDIO_RATE) { value ->
        repeat(5) {
            i[step] = (0.42 * cos(phase)).toFloat()
            q[step] = (0.42 * sin(phase)).toFloat()
            phase += 2 * PI * (15_000 + 2100 * value) / 240_000
            if (phase > 2 * PI) phase -= 2 * PI
            step++
            if (step == i.size) flush()
        }
    }.picture(SstvMode.ROBOT_36)
    flush()
    monitor.decoder.finish()
    val image = checkNotNull(monitor.completed)
    println("OK | IQ 240 kS/s → demodulação NFM → SSTV | " + checkColors(image, SstvMode.ROBOT_36))
    return image
}

internal fun sstvVerification(): SstvEvent.Image {
    for (mode in SstvMode.entries) {
        val monitor = Monitor(48_000)
        AudioFixture(48_000, shift = 62.0, stretch = 1.001, noise = 0.024f, write = monitor::write).picture(mode)
        monitor.flush()
        monitor.decoder.finish()
        println("OK | ${mode.label} | " + checkColors(checkNotNull(monitor.completed) { "${mode.label}: ${monitor.partial?.rows ?: 0} linhas" }, mode))
    }
    val invalid = Monitor(48_000)
    AudioFixture(48_000, write = invalid::write).apply {
        header(8, badParity = true)
        tone(1500.0, 30.0)
    }
    invalid.flush()
    check(invalid.partial == null)
    println("OK | VIS | paridade incorreta rejeitada")
    val truncated = Monitor(48_000)
    AudioFixture(48_000, write = truncated::write).picture(SstvMode.ROBOT_36, lines = 18)
    truncated.flush()
    truncated.decoder.finish()
    check(truncated.completed == null && (truncated.partial?.rows ?: 0) in 17..18)
    println("OK | quadro interrompido | imagem parcial preservada")
    checkWav()
    return checkSdr()
}

fun main(args: Array<String>) {
    val decoded = sstvVerification()
    if (args.isEmpty()) return
    require(args.size == 2 && args[0] == "--fixtures")
    val destination = File(args[1]).apply { mkdirs() }
    File(destination, "robot36.wav").writeBytes(wavFixture())
    val image = BufferedImage(decoded.mode.width, decoded.mode.height, BufferedImage.TYPE_INT_RGB)
    image.setRGB(0, 0, image.width, image.height, decoded.pixels, 0, image.width)
    check(ImageIO.write(image, "png", File(destination, "robot36-decoded.png")))
    File(destination, "robot36-960k.u8").outputStream().buffered().use { out ->
        var carrier = 0.0
        AudioFixture(AUDIO_RATE) { audio ->
            repeat(20) {
                out.write((127.5 + 0.45 * 128 * cos(carrier)).roundToInt())
                out.write((127.5 + 0.45 * 128 * sin(carrier)).roundToInt())
                carrier += 2 * PI * (15_000 + 2100 * audio) / 960_000
                if (carrier > 2 * PI) carrier -= 2 * PI
            }
        }.picture(SstvMode.ROBOT_36)
    }
}

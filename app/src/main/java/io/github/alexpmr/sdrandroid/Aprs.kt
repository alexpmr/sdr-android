package io.github.alexpmr.sdrandroid

import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private const val BAUD = 1_200
private const val MARK = 1_200
private const val SPACE = 2_200

/** Quadro AX.25 UI, com as repetidoras já usadas marcadas com asterisco. */
internal data class Ax25Frame(val source: String, val destination: String, val path: List<String>, val info: String) {
    val tnc2 get() = "$source>${(listOf(destination) + path).joinToString(",")}:$info"

    fun encode(): ByteArray {
        val calls = listOf(destination, source) + path
        val body = calls.flatMapIndexed { index, call -> address(call, index == calls.lastIndex) } +
            listOf(0x03, 0xF0) + info.map { it.code and 255 }
        val bytes = ByteArray(body.size) { body[it].toByte() }
        val check = crc(bytes, bytes.size)
        return bytes + byteArrayOf(check.toByte(), (check shr 8).toByte())
    }

    private fun address(call: String, last: Boolean): List<Int> {
        val name = call.removeSuffix("*").substringBefore('-').padEnd(6)
        val ssid = call.removeSuffix("*").substringAfter('-', "0").toInt()
        return name.map { it.code shl 1 } +
            (0x60 or (ssid shl 1) or (if (call.endsWith("*")) 0x80 else 0) or (if (last) 1 else 0))
    }

    companion object {
        /** Nulo se o quadro estiver corrompido. */
        fun decode(data: ByteArray, size: Int): Ax25Frame? {
            if (size < 18) return null
            val end = size - 2
            if (crc(data, end) != ((data[end].toInt() and 255) or ((data[end + 1].toInt() and 255) shl 8))) return null
            val calls = mutableListOf<String>()
            var at = 0
            do {
                if (at + 7 > end || calls.size == 10) return null
                val name = String(CharArray(6) { ((data[at + it].toInt() and 255) shr 1).toChar() }).trim()
                val flags = data[at + 6].toInt() and 255
                val ssid = flags shr 1 and 15
                val repeated = calls.size >= 2 && flags and 0x80 != 0
                calls += name + (if (ssid == 0) "" else "-$ssid") + (if (repeated) "*" else "")
                at += 7
            } while (flags and 1 == 0)
            if (calls.size < 2 || at + 2 > end) return null
            return Ax25Frame(calls[1], calls[0], calls.drop(2), String(data, at + 2, end - at - 2, Charsets.ISO_8859_1))
        }

        private fun crc(data: ByteArray, size: Int): Int {
            var value = 0xFFFF
            for (index in 0 until size) {
                value = value xor (data[index].toInt() and 255)
                repeat(8) { value = if (value and 1 != 0) (value shr 1) xor 0x8408 else value shr 1 }
            }
            return value xor 0xFFFF
        }
    }
}

/** Áudio AFSK de um quadro, para o simulador e os testes. */
internal fun afskAudio(frame: Ax25Frame, rate: Int = AUDIO_RATE): FloatArray {
    val flag = listOf(0, 1, 1, 1, 1, 1, 1, 0)
    val bits = mutableListOf<Int>()
    repeat(40) { bits += flag }
    var ones = 0
    for (byte in frame.encode()) for (shift in 0..7) {
        val bit = byte.toInt() shr shift and 1
        bits += bit
        ones = if (bit == 1) ones + 1 else 0
        if (ones == 5) {
            bits += 0
            ones = 0
        }
    }
    repeat(3) { bits += flag }
    var level = 1
    val tones = bits.map { if (it == 0) level = level xor 1; if (level == 1) MARK else SPACE }
    var phase = 0.0
    return FloatArray(tones.size * rate / BAUD) { index ->
        phase += 2 * PI * tones[minOf((index.toLong() * BAUD / rate).toInt(), tones.lastIndex)] / rate
        sin(phase).toFloat()
    }
}

/** AFSK de 1200 baud. Cinco comparadores compensam a ênfase diferente de cada transmissor. */
internal class AprsDecoder(private val rate: Int, private val onFrame: (Ax25Frame) -> Unit) {
    private val filters = listOf(Biquad.highPass(900.0, rate), Biquad.lowPass(2_600.0, rate))
    private val mark = Correlator(MARK, rate)
    private val space = Correlator(SPACE, rate)
    private val slicers = listOf(0.5f, 0.7f, 1f, 1.4f, 2f).map { Slicer(it) }
    private val recent = mutableMapOf<String, Long>()
    private var position = 0L

    fun accept(samples: FloatArray, count: Int) {
        for (index in 0 until count) {
            position++
            val value = filters.fold(samples[index].toDouble()) { x, filter -> filter.push(x) }
            val high = mark.push(value)
            val low = space.push(value)
            for (slicer in slicers) slicer.push(high > slicer.gain * low)
        }
    }

    private fun received(frame: Ax25Frame) {
        // Os comparadores costumam entregar o mesmo quadro ao mesmo tempo.
        recent.values.removeAll { position - it > 2L * rate }
        if (recent.put(frame.tnc2, position) == null) onFrame(frame)
    }

    /** Amplitude de um tom no último bit de áudio. */
    private class Correlator(frequency: Int, rate: Int) {
        private val size = (rate.toDouble() / BAUD).roundToInt()
        private val i = DoubleArray(size)
        private val q = DoubleArray(size)
        private val step = 2 * PI * frequency / rate
        private var phase = 0.0
        private var cursor = 0

        fun push(value: Double): Double {
            i[cursor] = value * cos(phase)
            q[cursor] = value * sin(phase)
            phase += step
            if (phase > 2 * PI) phase -= 2 * PI
            if (++cursor == size) cursor = 0
            val a = i.sum()
            val b = q.sum()
            return sqrt(a * a + b * b)
        }
    }

    /** Recupera o relógio dos bits, desfaz o NRZI e separa os quadros HDLC. */
    private inner class Slicer(val gain: Float) {
        private val step = BAUD.toDouble() / rate
        private var phase = 0.0
        private var symbol = false
        private var sampled = false
        private var shift = 0
        private var ones = 0
        private var inFrame = false
        private val data = ByteArray(400)
        private var bits = 0

        fun push(value: Boolean) {
            if (value != symbol) {
                // A transição deve cair no meio entre duas leituras.
                phase += 0.3 * (0.5 - phase)
                symbol = value
            }
            phase += step
            if (phase < 1) return
            phase -= 1
            bit(if (value == sampled) 1 else 0)
            sampled = value
        }

        private fun bit(value: Int) {
            shift = (shift shl 1 or value) and 255
            if (shift == 0x7E) {
                // Os 7 primeiros bits do marcador já entraram no quadro.
                val size = bits - 7
                if (inFrame && size >= 18 * 8 && size % 8 == 0) Ax25Frame.decode(data, size / 8)?.let(::received)
                inFrame = true
                bits = 0
                ones = 0
                return
            }
            if (!inFrame) return
            if (value == 1) ones++
            else {
                val stuffed = ones == 5
                ones = 0
                if (stuffed) return
            }
            if (ones > 6 || bits == data.size * 8) {
                inFrame = false
                return
            }
            val mask = 1 shl (bits % 8)
            data[bits / 8] = (if (value == 1) data[bits / 8].toInt() or mask else data[bits / 8].toInt() and mask.inv()).toByte()
            bits++
        }
    }
}

/** O que um pacote APRS diz, pronto para mostrar. */
internal data class AprsReport(
    val latitude: Double? = null,
    val longitude: Double? = null,
    val speedKmh: Int? = null,
    val course: Int? = null,
    val altitude: Int? = null,
    val text: String = ""
) {
    fun describe(): String = listOfNotNull(
        latitude?.let { "${degrees(it, 'N', 'S')} ${degrees(longitude ?: 0.0, 'L', 'O')}" },
        speedKmh?.takeIf { it > 0 }?.let { "$it km/h" + (course?.let { angle -> ", $angle°" }.orEmpty()) },
        altitude?.let { "$it m" },
        text.trim().ifEmpty { null }
    ).joinToString("  ·  ").ifEmpty { "Pacote sem texto" }

    private fun degrees(value: Double, positive: Char, negative: Char) =
        String.format(Locale.forLanguageTag("pt-BR"), "%.4f° %c", abs(value), if (value >= 0) positive else negative)

    companion object {
        private val PLAIN = Regex("""^(\d{2})([\d ]{2}\.[\d ]{2})([NS])(.)(\d{3})([\d ]{2}\.[\d ]{2})([EW])(.)(.*)$""", RegexOption.DOT_MATCHES_ALL)
        private val VECTOR = Regex("""^(\d{3})/(\d{3})""")
        private val ALTITUDE = Regex("""/A=(-?\d{5,6})""")
        private val MIC_E_ALTITUDE = Regex("""(.{3})\}""")

        fun of(frame: Ax25Frame): AprsReport {
            val info = frame.info
            return runCatching {
                when (info.firstOrNull()) {
                    '!', '=' -> position(info.drop(1))
                    '/', '@' -> position(info.drop(8))
                    '`', '\'', '\u001c', '\u001d' -> micE(frame.destination, info)
                    '>' -> AprsReport(text = info.drop(1))
                    ':' -> AprsReport(text = "Para ${info.substring(1, 10).trim()}: ${info.drop(11).substringBeforeLast('{')}")
                    ';' -> position(info.drop(18))?.let { it.copy(text = "${info.substring(1, 10).trim()} ${it.text}") }
                    else -> null
                }
            }.getOrNull() ?: AprsReport(text = info)
        }

        private fun position(body: String): AprsReport? {
            val plain = PLAIN.find(body)?.groupValues
            val base = if (plain != null) {
                fun angle(degrees: String, minutes: String, negative: Boolean) =
                    (degrees.toInt() + minutes.replace(' ', '0').toDouble() / 60) * if (negative) -1 else 1
                AprsReport(angle(plain[1], plain[2], plain[3] == "S"), angle(plain[5], plain[6], plain[7] == "W"), text = plain[9])
            } else compressed(body) ?: return null
            var report = base
            VECTOR.find(report.text)?.let {
                report = report.copy(
                    course = it.groupValues[1].toInt(), speedKmh = (it.groupValues[2].toInt() * 1.852).roundToInt(),
                    text = report.text.drop(7)
                )
            }
            ALTITUDE.find(report.text)?.let {
                report = report.copy(
                    altitude = (it.groupValues[1].toInt() * 0.3048).roundToInt(), text = report.text.replace(it.value, "")
                )
            }
            return report
        }

        private fun compressed(body: String): AprsReport? {
            if (body.length < 13 || body[0].isDigit()) return null
            val latitude = 90 - base91(body.substring(1, 5)) / 380_926.0
            val longitude = -180 + base91(body.substring(5, 9)) / 190_463.0
            if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
            val first = body[10].code - 33
            val second = body[11].code - 33
            val report = AprsReport(latitude, longitude, text = body.drop(13))
            return when {
                body[10] == ' ' -> report
                (body[12].code - 33) and 0x18 == 0x10 ->
                    report.copy(altitude = (1.002.pow(first * 91 + second) * 0.3048).roundToInt())
                first in 0..89 -> report.copy(course = first * 4, speedKmh = ((1.08.pow(second) - 1) * 1.852).roundToInt())
                else -> report
            }
        }

        /** No Mic-E, a latitude vai no destino e o resto em bytes deslocados de 28. */
        private fun micE(destination: String, info: String): AprsReport? {
            val call = destination.substringBefore('-')
            if (call.length != 6 || info.length < 9) return null
            val digits = call.map {
                when (it) {
                    in '0'..'9' -> it - '0'
                    in 'A'..'J' -> it - 'A'
                    in 'P'..'Y' -> it - 'P'
                    else -> 0
                }
            }
            val latitude = digits[0] * 10 + digits[1] +
                (digits[2] * 10 + digits[3] + (digits[4] * 10 + digits[5]) / 100.0) / 60
            var degrees = info[1].code - 28 + if (call[4] in 'P'..'Z') 100 else 0
            if (degrees in 180..189) degrees -= 80 else if (degrees in 190..199) degrees -= 190
            val minutes = (info[2].code - 28) % 60 + (info[3].code - 28) / 100.0
            val longitude = degrees + minutes / 60
            val middle = info[5].code - 28
            val speed = ((info[4].code - 28) * 10 + middle / 10) % 800
            val course = (middle % 10 * 100 + info[6].code - 28) % 400
            var text = info.drop(9)
            val altitude = MIC_E_ALTITUDE.find(text)?.let {
                text = text.replace(it.value, "")
                base91(it.groupValues[1]) - 10_000
            }
            return AprsReport(
                if (call[3] in 'P'..'Z') latitude else -latitude,
                if (call[5] in 'P'..'Z') -longitude else longitude,
                (speed * 1.852).roundToInt(), course, altitude, text.trimStart('`', '\'', '>', ']')
            )
        }

        private fun base91(text: String) = text.fold(0) { value, char -> value * 91 + (char.code - 33) }
    }
}

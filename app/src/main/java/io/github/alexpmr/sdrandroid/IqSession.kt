package io.github.alexpmr.sdrandroid

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Trecho contínuo de uma gravação IQ: primeira amostra, horário em ms e frequência central. */
internal data class IqSegment(val start: Long, val timeMs: Long, val center: Long)

/**
 * Cabeçalho das gravações IQ, igual ao do app para PC (pt2vhf/iq_session.py): WAV comum, que vira RF64 acima
 * de 4 GB, com um bloco `pt2v` em JSON que guarda o horário e o centro de cada trecho.
 */
internal object IqSessionFormat {
    const val META = 32 * 1024
    const val DATA = 12 + 8 + 28 + 8 + 16 + 8 + META + 8
    private const val RIFF_LIMIT = 0xFFFFFFFFL - META
    private const val NAME = "\"format\":\"pt2vhf-iq-session\""
    private val SEGMENT = Regex("""\[\s*(\d+)\s*,\s*([-+.\deE]+)\s*,\s*([-+.\deE]+)\s*]""")

    /** Devolve o cabeçalho e, se a lista não couber nele, o bloco completo que vai depois dos dados. */
    fun header(rate: Int, bits: Int, frames: Long, segments: List<IqSegment>, app: String): Pair<ByteBuffer, ByteBuffer?> {
        val frame = bits / 4
        val bytes = frames * frame
        val complete = json(rate, segments, app, false)
        var meta = complete
        var kept = segments.size
        while (meta.size > META) {
            kept = kept * 4 / 5
            meta = json(rate, segments.subList(0, kept), app, true)
        }
        val tail = if (meta === complete) null else {
            val size = complete.size + complete.size % 2
            ByteBuffer.allocate(8 + size).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("pt2v".toByteArray()).putInt(size).put(complete)
                while (hasRemaining()) put(' '.code.toByte())
                flip()
            }
        }
        val riff = DATA - 8 + bytes + (tail?.remaining() ?: 0)
        val large = riff > RIFF_LIMIT
        val header = ByteBuffer.allocate(DATA).order(ByteOrder.LITTLE_ENDIAN).apply {
            put((if (large) "RF64" else "RIFF").toByteArray()).putInt(if (large) -1 else riff.toInt()).put("WAVE".toByteArray())
            put((if (large) "ds64" else "JUNK").toByteArray()).putInt(28)
            putLong(if (large) riff else 0).putLong(if (large) bytes else 0).putLong(if (large) frames else 0).putInt(0)
            put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(rate).putInt(rate * frame)
            putShort(frame.toShort()).putShort(bits.toShort())
            put("pt2v".toByteArray()).putInt(META).put(meta)
            repeat(META - meta.size) { put(' '.code.toByte()) }
            put("data".toByteArray()).putInt(if (large) -1 else bytes.toInt())
            flip()
        }
        return header to tail
    }

    private fun json(rate: Int, segments: List<IqSegment>, app: String, partial: Boolean) = buildString {
        append("{").append(NAME).append(",\"version\":1,\"sample_rate\":").append(rate)
        append(",\"app\":\"").append(app).append("\",\"segments\":[")
        segments.joinTo(this, ",") { "[${it.start},${it.timeMs / 1000}.${(it.timeMs % 1000).toString().padStart(3, '0')},${it.center}]" }
        append("]")
        if (partial) append(",\"partial\":true")
        append("}")
    }.toByteArray(Charsets.US_ASCII)

    /** Trechos em ordem, ou nulo se o bloco não for deste formato. */
    fun segments(meta: ByteArray): List<IqSegment>? {
        val text = String(meta, Charsets.UTF_8)
        if (NAME !in text) return null
        val result = ArrayList<IqSegment>()
        for (match in SEGMENT.findAll(text, maxOf(text.indexOf("\"segments\""), 0))) {
            val start = match.groupValues[1].toLongOrNull() ?: continue
            val time = match.groupValues[2].toDoubleOrNull() ?: continue
            val center = match.groupValues[3].toDoubleOrNull()?.toLong()?.takeIf { it in 1..MAX_CENTER } ?: continue
            if (start > (result.lastOrNull()?.start ?: -1)) result += IqSegment(start, Math.round(time * 1000), center)
        }
        return result
    }

    fun isPartial(meta: ByteArray) = "\"partial\":true" in String(meta, Charsets.UTF_8)

    /** O PC grava com receptores que passam do limite de sintonia do app. */
    private const val MAX_CENTER = 100_000_000_000L
}

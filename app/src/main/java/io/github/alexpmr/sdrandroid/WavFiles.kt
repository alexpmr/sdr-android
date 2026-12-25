package io.github.alexpmr.sdrandroid

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SeekableByteChannel
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.locks.LockSupport
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Grava PCM de 16 bits numa thread própria, para a escrita não atrasar a recepção.
 * [onFinished] recebe nulo quando o arquivo ficou completo, ou o motivo de ter parado antes.
 */
internal class WavRecorder(
    private val channel: SeekableByteChannel,
    private val rate: Int,
    private val channels: Int,
    private val limit: Long = MAX_BYTES,
    private val onFinished: (String?) -> Unit
) : Closeable {
    private val queue = ArrayBlockingQueue<ByteBuffer>(QUEUE)
    @Volatile private var closing = false
    @Volatile private var failure: String? = null
    /** Bytes de áudio já aceitos. */
    @Volatile var size = 0L
        private set
    val seconds get() = size / (rate * channels * 2L)
    private val worker = Thread(::run, "PT2VHF-WAV").apply { start() }

    /** Aceita um canal, ou I e Q em [second]. Nunca espera pelo disco. */
    @Synchronized
    fun write(first: FloatArray, second: FloatArray?, count: Int) {
        if (closing) return
        val buffer = ByteBuffer.allocate(count * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (index in 0 until count) {
            buffer.putShort(pcm(first[index]))
            if (second != null) buffer.putShort(pcm(second[index]))
        }
        buffer.flip()
        if (size + buffer.remaining() > limit) return end("O arquivo chegou ao tamanho máximo.")
        val bytes = buffer.remaining()
        if (!queue.offer(buffer)) return end("O armazenamento não acompanhou a gravação.")
        size += bytes
    }

    @Synchronized
    private fun end(reason: String?) {
        if (closing) return
        failure = reason
        closing = true
    }

    /** Termina com um motivo a mostrar. O que já foi gravado continua válido. */
    fun close(reason: String?) = end(reason)

    override fun close() = end(null)

    /** Espera o arquivo ficar pronto. */
    fun join(timeoutMs: Long) = worker.join(timeoutMs)

    private fun run() {
        try {
            channel.use {
                writeFully(header(0))
                var written = 0L
                while (true) {
                    val next = queue.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS)
                    if (next == null) {
                        if (closing && queue.isEmpty()) break
                        continue
                    }
                    val bytes = next.remaining()
                    writeFully(next)
                    written += bytes
                }
                channel.position(0)
                writeFully(header(written))
            }
        } catch (error: Exception) {
            end(null)
            failure = "A gravação parou: ${error.localizedMessage ?: "falha no armazenamento"}."
        }
        onFinished(failure)
    }

    private fun writeFully(buffer: ByteBuffer) {
        while (buffer.hasRemaining()) channel.write(buffer)
    }

    private fun header(bytes: Long): ByteBuffer = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()).putInt((bytes + 36).toInt()).put("WAVEfmt ".toByteArray()).putInt(16)
        putShort(1).putShort(channels.toShort()).putInt(rate).putInt(rate * channels * 2)
        putShort((channels * 2).toShort()).putShort(16).put("data".toByteArray()).putInt(bytes.toInt())
        flip()
    }

    private fun pcm(value: Float) = (value.coerceIn(-1f, 1f) * 32_767).toInt().toShort()

    companion object {
        /** O WAV guarda o tamanho em 32 bits. */
        const val MAX_BYTES = 4_200_000_000L
        private const val QUEUE = 100
    }
}

/** Frequência central que os programas de SDR põem no nome do arquivo, como 145415000Hz ou 145415kHz. */
internal fun centerFromName(name: String): Long? {
    val match = Regex("""(?<![\d.])(\d+(?:[.]\d+)?)\s*(MHz|kHz|Hz)""", RegexOption.IGNORE_CASE).find(name) ?: return null
    val unit = when (match.groupValues[2].lowercase()) { "mhz" -> 1e6; "khz" -> 1e3; else -> 1.0 }
    return (match.groupValues[1].toDouble() * unit).toLong().takeIf { it in MIN_FREQUENCY..MAX_FREQUENCY }
}

/** Reproduz em tempo real uma gravação IQ em WAV estéreo e recomeça quando ela termina. */
internal class WavIqSource(
    private val center: Long,
    private val pace: Boolean = true,
    private val open: () -> InputStream
) : IqSource {
    override val fixedCenter get() = center
    private var file = IqWav(open())
    override val rate = if (file.rate > 240_000) 960_000 else 240_000
    /** Parte da captura que o arquivo realmente preenche. */
    val fileRate = file.rate
    private var resampler = IqResampler(file.rate, rate)
    private var nextBlock = 0L
    @Volatile private var closed = false

    override fun open(center: Long) {
        nextBlock = System.nanoTime()
    }

    override fun tune(center: Long) = Unit

    override fun read(i: FloatArray, q: FloatArray) {
        while (pace && !closed) {
            val delay = nextBlock - System.nanoTime()
            if (delay <= 0) break
            LockSupport.parkNanos(delay)
            if (Thread.currentThread().isInterrupted) throw IOException("Fonte interrompida.")
        }
        if (closed) throw IOException("Fonte interrompida.")
        var restarted = false
        resampler.read(i, q) { a, b ->
            var count = file.read(a, b)
            if (count == 0) {
                if (restarted) throw IOException("O arquivo IQ não tem amostras.")
                restarted = true
                file.close()
                file = IqWav(open())
                count = file.read(a, b)
            }
            count
        }
        nextBlock = maxOf(nextBlock, System.nanoTime() - 30_000_000L) + i.size * 1_000_000_000L / rate
    }

    override fun explain(error: Exception) = "O arquivo IQ não pôde ser lido: ${error.localizedMessage ?: "formato inválido"}"

    override fun close() {
        closed = true
        runCatching { file.close() }
    }
}

/** WAV estéreo com I à esquerda e Q à direita, em PCM de 8 ou 16 bits ou ponto flutuante de 32. */
private class IqWav(stream: InputStream) : Closeable {
    private val input = BufferedInputStream(stream, 256 * 1024)
    val rate: Int
    private val bytesPerValue: Int
    private var remaining: Long
    private var bytes = ByteArray(0)

    init {
        try {
            require(text() == "RIFF") { "não é um WAV." }
            number(4)
            require(text() == "WAVE") { "não é um WAV." }
            var found: Pair<Int, Int>? = null
            while (true) {
                val chunk = text()
                val size = number(4)
                if (chunk == "data") {
                    // Gravações interrompidas ou maiores que 4 GB trazem um tamanho que não vale.
                    remaining = if (size == 0L || size >= 0xFFFFFF00L) Long.MAX_VALUE else size
                    break
                }
                if (chunk != "fmt ") {
                    skip(size + size % 2)
                    continue
                }
                var codec = number(2).toInt()
                val channels = number(2)
                val speed = number(4)
                number(4)
                number(2)
                val bits = number(2).toInt()
                var left = size - 16
                if (codec == 0xFFFE && left >= 10) {
                    number(4)
                    number(4)
                    codec = number(2).toInt()
                    left -= 10
                }
                skip(left + size % 2)
                require(channels == 2L) { "é preciso um WAV estéreo, com I e Q." }
                require(codec == 1 && bits in setOf(8, 16) || codec == 3 && bits == 32) { "use PCM de 8 ou 16 bits ou float de 32." }
                require(speed in 8_000..10_000_000) { "taxa de $speed amostras por segundo não suportada." }
                found = speed.toInt() to bits / 8
            }
            val (speed, width) = requireNotNull(found) { "falta o formato do WAV." }
            rate = speed
            bytesPerValue = width
        } catch (error: Exception) {
            input.close()
            throw if (error is EOFException) IOException("arquivo incompleto.") else error
        }
    }

    fun read(i: FloatArray, q: FloatArray): Int {
        val frame = bytesPerValue * 2
        val wanted = minOf(i.size.toLong(), remaining / frame).toInt() * frame
        if (bytes.size < wanted) bytes = ByteArray(wanted)
        var length = 0
        while (length < wanted) {
            val count = input.read(bytes, length, wanted - length)
            if (count < 0) break
            length += count
        }
        remaining = if (length < wanted) 0 else remaining - length
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val count = length / frame
        for (index in 0 until count) {
            i[index] = value(buffer, index * frame)
            q[index] = value(buffer, index * frame + bytesPerValue)
        }
        return count
    }

    private fun value(buffer: ByteBuffer, at: Int): Float = when (bytesPerValue) {
        1 -> ((buffer.get(at).toInt() and 255) - 127.5f) / 128f
        2 -> buffer.getShort(at) / 32_768f
        else -> buffer.getFloat(at).takeIf(Float::isFinite) ?: 0f
    }

    private fun byte() = input.read().also { if (it < 0) throw EOFException() }
    private fun text() = String(CharArray(4) { byte().toChar() })
    private fun number(size: Int) = (0 until size).fold(0L) { value, index -> value or (byte().toLong() shl 8 * index) }
    private fun skip(length: Long) {
        var left = length
        while (left > 0) {
            val skipped = input.skip(left)
            if (skipped > 0) left -= skipped else { byte(); left-- }
        }
    }

    override fun close() = input.close()
}

/** Converte a taxa do arquivo para uma das que o receptor aceita, com um filtro sinc por fase. */
private class IqResampler(from: Int, to: Int) {
    private val ratio = from.toDouble() / to
    private val direct = from == to
    private val half = ceil(16 * maxOf(1.0, ratio)).toInt()
    private val cutoff = 0.46 * minOf(1.0, 1 / ratio)
    private val table = Array(PHASES + 1) { phase ->
        val row = DoubleArray(half * 2) { tap ->
            val x = tap - half + 1 - phase.toDouble() / PHASES
            val sinc = if (abs(x) < 1e-9) 2 * cutoff else sin(2 * PI * cutoff * x) / (PI * x)
            sinc * (0.5 + 0.5 * cos(PI * (x / half).coerceIn(-1.0, 1.0)))
        }
        val sum = row.sum()
        FloatArray(row.size) { (row[it] / sum).toFloat() }
    }
    private val inI = FloatArray(BLOCK)
    private val inQ = FloatArray(BLOCK)
    private var historyI = FloatArray(half * 2 + BLOCK)
    private var historyQ = FloatArray(half * 2 + BLOCK)
    private var available = half * 2
    private var position = 0.0
    private var held = 0
    private var used = 0

    fun read(i: FloatArray, q: FloatArray, source: (FloatArray, FloatArray) -> Int) {
        for (index in i.indices) {
            if (direct) {
                if (used == held) {
                    held = source(inI, inQ)
                    used = 0
                }
                if (held == 0) throw IOException("sem amostras.")
                i[index] = inI[used]
                q[index] = inQ[used++]
                continue
            }
            while (floor(position).toInt() + half * 2 > available) refill(source)
            val base = floor(position).toInt()
            val row = table[((position - base) * PHASES + 0.5).toInt()]
            var a = 0f
            var b = 0f
            for (tap in row.indices) {
                a += historyI[base + tap] * row[tap]
                b += historyQ[base + tap] * row[tap]
            }
            i[index] = a
            q[index] = b
            position += ratio
        }
    }

    private fun refill(source: (FloatArray, FloatArray) -> Int) {
        val drop = minOf(floor(position).toInt(), available)
        historyI.copyInto(historyI, 0, drop, available)
        historyQ.copyInto(historyQ, 0, drop, available)
        available -= drop
        position -= drop
        val count = source(inI, inQ)
        if (count == 0) throw IOException("sem amostras.")
        inI.copyInto(historyI, available, 0, count)
        inQ.copyInto(historyQ, available, 0, count)
        available += count
    }

    private companion object {
        const val PHASES = 128
        const val BLOCK = 4_096
    }
}

package io.github.alexpmr.sdrandroid

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.EOFException
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SeekableByteChannel
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Grava PCM numa thread própria, para a escrita não atrasar a recepção. Em IQ, com dois canais, o arquivo não tem
 * o limite de 4 GB e guarda o horário e o centro de cada trecho, como descrito em [IqSessionFormat].
 * [onFinished] recebe nulo quando o arquivo ficou completo, ou o motivo de ter parado antes.
 */
internal class WavRecorder(
    private val channel: SeekableByteChannel,
    private val rate: Int,
    private val channels: Int,
    private val limit: Long = MAX_BYTES,
    private val bits: Int = 16,
    private val app: String = "Android",
    private val onFinished: (String?) -> Unit
) : Closeable {
    private class Block(val data: ByteBuffer, val segment: IqSegment?)

    private val session = channels == 2
    private val frame = channels * bits / 8
    private val queue = ArrayBlockingQueue<Block>(QUEUE)
    private val segments = ArrayList<IqSegment>()
    private var lastCenter = -1L
    @Volatile private var closing = false
    @Volatile private var failure: String? = null
    /** Bytes de áudio já aceitos. */
    @Volatile var size = 0L
        private set
    /** Blocos perdidos em IQ porque o armazenamento não acompanhou. */
    @Volatile var lost = 0
        private set
    val seconds get() = size / (rate.toLong() * frame)
    private val worker = Thread(::run, "PT2VHF-WAV").apply { start() }

    /** Aceita um canal, ou I e Q em [second], recebidos em torno de [center]. Nunca espera pelo disco. */
    @Synchronized
    fun write(first: FloatArray, second: FloatArray?, count: Int, center: Long = 0, timeMs: Long = System.currentTimeMillis()) {
        if (closing) return
        val buffer = ByteBuffer.allocate(count * frame).order(ByteOrder.LITTLE_ENDIAN)
        for (index in 0 until count) {
            put(buffer, first[index])
            if (second != null) put(buffer, second[index])
        }
        buffer.flip()
        if (size + buffer.remaining() > limit) return end("O arquivo chegou ao tamanho máximo.")
        val bytes = buffer.remaining()
        val segment = if (session && center != lastCenter) IqSegment(size / frame, timeMs, center) else null
        if (!queue.offer(Block(buffer, segment))) {
            if (!session) return end("O armazenamento não acompanhou a gravação.")
            // Uma pausa curta do armazenamento não encerra uma sessão longa: a falha fica marcada no horário.
            lost++
            lastCenter = -1
            return
        }
        lastCenter = center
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
                var flushed = System.nanoTime()
                while (true) {
                    val next = queue.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS)
                    if (next == null) {
                        if (closing && queue.isEmpty()) break
                        continue
                    }
                    val bytes = next.data.remaining()
                    next.segment?.let(segments::add)
                    writeFully(next.data)
                    written += bytes
                    // Mantém a gravação aproveitável se o app for encerrado no meio dela.
                    if (session && System.nanoTime() - flushed > 5_000_000_000L) {
                        flushed = System.nanoTime()
                        channel.position(0)
                        writeFully(header(written))
                        channel.position(IqSessionFormat.DATA + written)
                    }
                }
                if (session) {
                    val (_, tail) = IqSessionFormat.header(rate, bits, written / frame, segments, app)
                    tail?.let(::writeFully)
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

    private fun header(bytes: Long): ByteBuffer =
        if (session) IqSessionFormat.header(rate, bits, bytes / frame, segments, app).first else audioHeader(bytes)

    private fun audioHeader(bytes: Long): ByteBuffer = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()).putInt((bytes + 36).toInt()).put("WAVEfmt ".toByteArray()).putInt(16)
        putShort(1).putShort(channels.toShort()).putInt(rate).putInt(rate * channels * 2)
        putShort((channels * 2).toShort()).putShort(16).put("data".toByteArray()).putInt(bytes.toInt())
        flip()
    }

    private fun put(buffer: ByteBuffer, value: Float) {
        if (bits == 8) buffer.put((value * 128 + 127.5f).roundToInt().coerceIn(0, 255).toByte())
        else buffer.putShort(pcm(value))
    }

    private fun pcm(value: Float) = (value.coerceIn(-1f, 1f) * 32_767).toInt().toShort()

    companion object {
        /** O WAV comum, usado no áudio, guarda o tamanho em 32 bits. */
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

/**
 * Reproduz em tempo real uma gravação IQ em WAV estéreo, com pausa e salto. O centro acompanha o que valia em cada
 * trecho da gravação; [center] serve para arquivos de outros programas, que não trazem essa informação.
 */
internal class WavIqSource(
    private val center: Long,
    private val pace: Boolean = true,
    @Volatile var loop: Boolean = true,
    private val open: () -> InputStream
) : IqSource {
    private var file = IqWav(open())
    private val segments = file.segments
    override val rate = if (file.rate > 240_000) 960_000 else 240_000
    /** Taxa do arquivo: a parte da captura que ele realmente preenche. */
    val fileRate = file.rate
    /** Duração em amostras do arquivo, ou nulo se ele não a informa. */
    val total: Long? = file.frames
    private var resampler = IqResampler(file.rate, rate)
    private var nextBlock = 0L
    private var credit = 0
    private var jumped = false
    private val seekRequest = AtomicLong(-1)
    @Volatile private var closed = false
    /** Amostra do arquivo que está sendo ouvida. */
    @Volatile var position = 0L
        private set
    @Volatile var paused = false
        private set
    @Volatile override var fixedCenter: Long = centerAt(0)
        private set

    private fun segmentAt(frame: Long): Int {
        val found = segments.binarySearchBy(frame) { it.start }
        return if (found >= 0) found else maxOf(-found - 2, 0)
    }

    private fun centerAt(frame: Long) = if (segments.isEmpty()) center else segments[segmentAt(frame)].center

    /** Horário original em ms, ou nulo se o arquivo não o traz. */
    fun timeAt(frame: Long): Long? =
        if (segments.isEmpty()) null else segments[segmentAt(frame)].let { it.timeMs + (frame - it.start) * 1000 / fileRate }

    fun seek(frame: Long) {
        val target = frame.coerceIn(0, maxOf((total ?: Long.MAX_VALUE) - 1, 0))
        position = target
        seekRequest.set(target)
    }

    fun pause(on: Boolean) {
        if (!on && total != null && position >= total) seek(0)
        paused = on
    }

    override fun takeJump() = jumped.also { jumped = false }

    override fun open(center: Long) {
        nextBlock = System.nanoTime()
    }

    override fun tune(center: Long) = Unit

    private fun moveTo(frame: Long) {
        if (!file.seek(frame)) {
            file.close()
            file = IqWav(open())
            file.skipTo(frame)
        }
        position = frame
        resampler = IqResampler(fileRate, rate)
        jumped = true
    }

    override fun read(i: FloatArray, q: FloatArray) {
        var produced = 0
        var restarted = false
        while (produced == 0) {
            waitTurn()
            val target = seekRequest.getAndSet(-1)
            if (target >= 0) moveTo(target)
            fixedCenter = centerAt(position)
            val end = segments.getOrNull(segmentAt(position) + 1)?.start ?: Long.MAX_VALUE
            var reached = false
            produced = resampler.read(i, q) { a, b ->
                val count = file.read(a, b, minOf(a.size.toLong(), end - position).toInt())
                position += count
                reached = count == 0
                count
            }
            // Um bloco nunca mistura dois trechos: o que falta dele fica em silêncio.
            if (reached && position < end) {
                if (restarted || position == 0L) throw IOException("O arquivo IQ não tem amostras.")
                if (loop) {
                    restarted = true
                    moveTo(0)
                } else if (produced == 0) paused = true
            } else if (reached) resampler = IqResampler(fileRate, rate)
        }
        i.fill(0f, produced)
        q.fill(0f, produced)
        nextBlock = maxOf(nextBlock, System.nanoTime() - 30_000_000L) + i.size * 1_000_000_000L / rate
    }

    /** Espera a hora do próximo bloco. Depois de uma pausa, os primeiros saem juntos para repor a folga do áudio. */
    private fun waitTurn() {
        while (!closed) {
            val held = paused && seekRequest.get() < 0
            if (held) {
                credit = audioBufferMs / 20
                LockSupport.parkNanos(50_000_000)
            } else {
                if (credit > 0) {
                    credit--
                    nextBlock = System.nanoTime()
                    break
                }
                val delay = nextBlock - System.nanoTime()
                if (!pace || delay <= 0) break
                LockSupport.parkNanos(delay)
            }
            if (Thread.currentThread().isInterrupted) throw IOException("Fonte interrompida.")
        }
        if (closed) throw IOException("Fonte interrompida.")
    }

    override fun explain(error: Exception) = "O arquivo IQ não pôde ser lido: ${error.localizedMessage ?: "formato inválido"}"

    override fun close() {
        closed = true
        runCatching { file.close() }
    }
}

/** WAV ou RF64 estéreo com I à esquerda e Q à direita, em PCM de 8 ou 16 bits ou ponto flutuante de 32. */
private class IqWav(private val stream: InputStream) : Closeable {
    private var input = BufferedInputStream(stream, 256 * 1024)
    val rate: Int
    private val bytesPerValue: Int
    private val dataStart: Long
    private val dataSize: Long
    private var consumed = 0L
    private var remaining: Long
    private var bytes = ByteArray(0)
    /** Quantidade de amostras, ou nulo se o arquivo não a informa. */
    val frames: Long?
    val segments: List<IqSegment>

    init {
        try {
            val container = text()
            require(container == "RIFF" || container == "RF64" || container == "BW64") { "não é um WAV." }
            number(4)
            require(text() == "WAVE") { "não é um WAV." }
            var found: Pair<Int, Int>? = null
            var large: Long? = null
            var meta: ByteArray? = null
            while (true) {
                val chunk = text()
                val size = number(4)
                if (chunk == "data") {
                    remaining = when {
                        size == 0xFFFFFFFFL && large != null -> large
                        // Gravações interrompidas ou maiores que 4 GB de outros programas trazem um tamanho que não vale.
                        size == 0L && meta == null || size >= 0xFFFFFF00L -> Long.MAX_VALUE
                        else -> size
                    }
                    break
                }
                if (chunk == "ds64" && size >= 16) {
                    number(8)
                    large = number(8)
                    skip(size - 16 + size % 2)
                    continue
                }
                if (chunk == "pt2v" && size <= MAX_META) {
                    meta = ByteArray(size.toInt()) { byte().toByte() }
                    skip(size % 2)
                    continue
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
            dataStart = consumed
            // Uma gravação interrompida pode ter menos dados do que o cabeçalho diz, ou não dizer.
            val room = runCatching { (stream as? FileInputStream)?.channel?.size() }.getOrNull()?.minus(dataStart)
            if (room != null && room >= 0) remaining = minOf(remaining, room)
            dataSize = remaining
            frames = (remaining / (width * 2)).takeIf { remaining != Long.MAX_VALUE }
            val whole = if (meta != null && IqSessionFormat.isPartial(meta)) trailer() else null
            val known = (whole ?: meta)?.let(IqSessionFormat::segments).orEmpty().filter { frames == null || it.start < frames }
            segments = if (known.isEmpty() || known[0].start == 0L) known else listOf(known[0].copy(start = 0)) + known.drop(1)
        } catch (error: Exception) {
            stream.close()
            throw if (error is EOFException) IOException("arquivo incompleto.") else error
        }
    }

    /** Lista completa de trechos, que vem depois dos dados quando não coube no cabeçalho. */
    private fun trailer(): ByteArray? = runCatching {
        val channel = (stream as FileInputStream).channel
        val back = channel.position()
        try {
            val head = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            channel.position(dataStart + dataSize)
            while (head.hasRemaining() && channel.read(head) >= 0) Unit
            val size = head.getInt(4)
            check(String(head.array(), 0, 4, Charsets.US_ASCII) == "pt2v" && size in 1..MAX_META)
            val body = ByteBuffer.allocate(size)
            while (body.hasRemaining() && channel.read(body) >= 0) Unit
            body.array()
        } finally {
            channel.position(back)
        }
    }.getOrNull()

    /** Salta sem reabrir. Falha em arquivos que chegam em sequência, como os de alguns serviços de nuvem. */
    fun seek(frame: Long): Boolean {
        val file = stream as? FileInputStream ?: return false
        val offset = frame * bytesPerValue * 2
        return runCatching { file.channel.position(dataStart + offset) }.isSuccess.also {
            if (!it) return@also
            input = BufferedInputStream(stream, 256 * 1024)
            remaining = if (dataSize == Long.MAX_VALUE) dataSize else maxOf(dataSize - offset, 0)
        }
    }

    /** Só para um arquivo recém-aberto. */
    fun skipTo(frame: Long) {
        val offset = frame * bytesPerValue * 2
        skip(offset)
        if (remaining != Long.MAX_VALUE) remaining -= offset
    }

    fun read(i: FloatArray, q: FloatArray, limit: Int = i.size): Int {
        val frame = bytesPerValue * 2
        val wanted = minOf(limit.toLong(), remaining / frame).toInt() * frame
        if (bytes.size < wanted) bytes = ByteArray(wanted)
        var length = 0
        while (length < wanted) {
            val count = input.read(bytes, length, wanted - length)
            if (count < 0) break
            length += count
        }
        remaining = if (length < wanted) 0 else if (remaining == Long.MAX_VALUE) remaining else remaining - length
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

    private fun byte() = input.read().also { if (it < 0) throw EOFException() else consumed++ }
    private fun text() = String(CharArray(4) { byte().toChar() })
    private fun number(size: Int) = (0 until size).fold(0L) { value, index -> value or (byte().toLong() shl 8 * index) }
    private fun skip(length: Long) {
        var left = length
        while (left > 0) {
            val skipped = input.skip(left)
            if (skipped > 0) {
                left -= skipped
                consumed += skipped
            } else { byte(); left-- }
        }
    }

    override fun close() = stream.close()

    private companion object {
        const val MAX_META = 64 * 1024 * 1024
    }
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

    /** Devolve quantas amostras produziu: menos que o pedido se [source] terminar. */
    fun read(i: FloatArray, q: FloatArray, source: (FloatArray, FloatArray) -> Int): Int {
        for (index in i.indices) {
            if (direct) {
                if (used == held) {
                    held = source(inI, inQ)
                    used = 0
                }
                if (held == 0) return index
                i[index] = inI[used]
                q[index] = inQ[used++]
                continue
            }
            while (floor(position).toInt() + half * 2 > available) if (!refill(source)) return index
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
        return i.size
    }

    private fun refill(source: (FloatArray, FloatArray) -> Int): Boolean {
        val drop = minOf(floor(position).toInt(), available)
        historyI.copyInto(historyI, 0, drop, available)
        historyQ.copyInto(historyQ, 0, drop, available)
        available -= drop
        position -= drop
        val count = source(inI, inQ)
        if (count == 0) return false
        inI.copyInto(historyI, available, 0, count)
        inQ.copyInto(historyQ, available, 0, count)
        available += count
        return true
    }

    private companion object {
        const val PHASES = 128
        const val BLOCK = 4_096
    }
}

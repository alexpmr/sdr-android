package io.github.alexpmr.sdrandroid

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Random
import java.util.concurrent.locks.LockSupport
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal interface IqSource : Closeable {
    val rate: Int
    /** Blocos de 20 ms a descartar após trocar o centro, ainda com IQ da frequência anterior. */
    val settleBlocks: Int get() = 0
    /** Folga de áudio que cobre o intervalo entre as entregas de IQ. */
    val audioBufferMs: Int get() = 84
    /** Centro de uma gravação, que não pode ser ressintonizada. */
    val fixedCenter: Long? get() = null
    /** Verdadeiro uma vez depois de cada salto numa gravação: o sinal deixou de ser contínuo. */
    fun takeJump() = false
    fun open(center: Long)
    fun tune(center: Long)
    fun read(i: FloatArray, q: FloatArray)
    /** Mensagem própria da fonte para uma falha, ou nulo para usar a mensagem geral. */
    fun explain(error: Exception): String? = null
}

/**
 * Descarta o IQ que já estava a caminho quando a frequência mudou. Lê sem esperar pelo áudio até as amostras
 * chegarem em tempo real, porque o atraso acumulado no driver pode passar de [IqSource.settleBlocks].
 */
internal fun IqSource.discardStale(i: FloatArray, q: FloatArray, now: () -> Long, stopped: () -> Boolean) {
    if (settleBlocks == 0) return
    val start = now()
    val settle = maxOf(settleBlocks * 20L, 160L)
    while (!stopped()) {
        val before = now()
        read(i, q)
        val after = now()
        val waited = after - before >= 4
        if (after - start >= settle && waited || after - start >= 3_000) return
    }
}

internal open class RtlTcpSource(private val endpoint: Endpoint) : IqSource {
    override val rate = 960_000
    override val settleBlocks = 3
    private val socket = Socket()
    private lateinit var input: DataInputStream
    private lateinit var output: DataOutputStream
    private var bytes = ByteArray(0)

    override fun open(center: Long) {
        connect()
        start(center)
    }

    protected fun connect() {
        socket.connect(InetSocketAddress(endpoint.host, endpoint.port), 4_000)
        socket.soTimeout = 2_500
        socket.tcpNoDelay = true
        input = DataInputStream(BufferedInputStream(socket.getInputStream(), 64 * 1024))
        output = DataOutputStream(socket.getOutputStream())
    }

    protected fun start(center: Long) {
        if (input.readInt() != 0x52544c30) throw IOException("O servidor não enviou o cabeçalho RTL0.")
        input.readInt() // Tipo de sintonizador.
        input.readInt() // Quantidade de níveis de ganho.
        command(0x02, rate)
        command(0x03, 0)
        tune(center)
    }

    override fun tune(center: Long) {
        command(0x01, center.toInt())
    }

    protected open fun supports(command: Int) = true

    @Synchronized
    protected fun command(id: Int, value: Int) {
        if (!supports(id)) return
        output.writeByte(id)
        output.writeInt(value)
        output.flush()
    }

    override fun read(i: FloatArray, q: FloatArray) {
        if (bytes.size != i.size * 2) bytes = ByteArray(i.size * 2)
        input.readFully(bytes)
        for (index in i.indices) {
            i[index] = ((bytes[index * 2].toInt() and 255) - 127.5f) / 128f
            q[index] = ((bytes[index * 2 + 1].toInt() and 255) - 127.5f) / 128f
        }
    }

    override fun close() = closeSocket()

    protected fun closeSocket() = socket.close()
}

internal class SimulatorSource(private val pace: Boolean = true) : IqSource {
    override val rate = 240_000
    private val random = Random(25)
    private val stations = DEMO_PRESETS.map { Station(it, rate) }
    private var visible = emptyList<Station>()
    private var nextBlock = 0L
    @Volatile private var closed = false

    override fun open(center: Long) {
        nextBlock = System.nanoTime()
        tune(center)
    }

    override fun tune(center: Long) {
        visible = stations.filter { station ->
            val offset = station.preset.frequency - center
            station.offset = 2.0 * PI * offset / rate
            kotlin.math.abs(offset) < rate * 0.48
        }
    }

    override fun read(i: FloatArray, q: FloatArray) {
        if (pace) {
            while (!closed) {
                val delay = nextBlock - System.nanoTime()
                if (delay <= 0) break
                LockSupport.parkNanos(delay)
                if (Thread.currentThread().isInterrupted) throw IOException("Fonte interrompida.")
            }
        }
        if (closed) throw IOException("Fonte interrompida.")
        for (index in i.indices) {
            i[index] = (random.nextFloat() - 0.5f) * 0.07f
            q[index] = (random.nextFloat() - 0.5f) * 0.07f
        }
        for (station in visible) station.add(i, q)
        nextBlock = maxOf(nextBlock, System.nanoTime() - 30_000_000L) + i.size * 1_000_000_000L / rate
    }

    override fun close() {
        closed = true
    }

    private class Station(val preset: Preset, private val rate: Int) {
        var offset = 0.0
        private var phase = 0.0
        private var audioPhase = 0.0
        private var audioPhase2 = 0.0
        private var sample = 0L
        private val audioStep = 2 * PI * (if (preset.mode == RadioMode.AM) 1_000 else 720) / rate
        private val audioStep2 = 2 * PI * 1_360 / rate
        private val nfmDeviation = 2 * PI * 2_500 / rate
        private val wfmDeviation = 2 * PI * 30_000 / rate

        fun add(i: FloatArray, q: FloatArray) {
            val mode = preset.mode
            for (index in i.indices) {
                val tone = sin(audioPhase)
                val tone2 = sin(audioPhase2)
                var amplitude = 0.32
                var sidePhase = 0.0
                when (mode) {
                    RadioMode.NFM -> phase += nfmDeviation * (0.75 * tone + 0.16 * tone2)
                    RadioMode.WFM -> phase += wfmDeviation * (0.75 * tone + 0.24 * tone2)
                    RadioMode.AM -> amplitude *= 1 + 0.56 * tone
                    RadioMode.USB -> sidePhase = audioPhase
                    RadioMode.LSB -> sidePhase = -audioPhase
                    RadioMode.DSB -> amplitude *= tone
                    RadioMode.RAW -> Unit
                    RadioMode.CW -> {
                        val key = (sample / (rate / 12)) % 16
                        if (key !in 0L..1L && key !in 4L..7L && key !in 10L..11L) amplitude = 0.0
                    }
                }
                i[index] += (amplitude * cos(phase + sidePhase)).toFloat()
                q[index] += (amplitude * sin(phase + sidePhase)).toFloat()
                phase = wrapped(phase + offset)
                audioPhase = wrapped(audioPhase + audioStep)
                audioPhase2 = wrapped(audioPhase2 + audioStep2)
                sample++
            }
        }

        private fun wrapped(phase: Double): Double = when {
            phase >= PI -> phase - 2 * PI
            phase < -PI -> phase + 2 * PI
            else -> phase
        }
    }
}

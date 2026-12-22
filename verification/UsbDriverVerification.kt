package io.github.alexpmr.sdrandroid

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

private const val EXIT = 0x7e
private const val TRANSFER = 256 * 1024

/** Imita o SDR driver: aceita um cliente por sessão, envia RTL0 e só termina com o comando de saída ou EOF. */
private class DriverFixture(private val serve: (Socket, DataInputStream, DataOutputStream) -> Unit) : AutoCloseable {
    private val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 4_000 }
    val port: Int get() = server.localPort
    private val result = CompletableFuture<Unit>()

    init {
        thread(isDaemon = true) {
            runCatching {
                server.accept().use { socket ->
                    socket.soTimeout = 4_000
                    val output = DataOutputStream(socket.getOutputStream())
                    output.writeInt(0x52544c30)
                    output.writeInt(5)
                    output.writeInt(29)
                    output.flush()
                    serve(socket, DataInputStream(socket.getInputStream()), output)
                }
            }.fold({ result.complete(Unit) }, { result.completeExceptionally(it) })
        }
    }

    fun await() { result.get(6, TimeUnit.SECONDS) }
    override fun close() = server.close()
}

private fun DataInputStream.next() = readUnsignedByte() to readInt()

private fun session(port: Int, commands: Set<Int>? = null) = UsbSession(port, commands, null)

private fun checkRequest(): String {
    val address = driverUri(14_423, captureCenter(145_430_000))
    check(address == "iqsrc://-a 127.0.0.1 -p 14423 -s 960000 -f 145415000 -g 0") { address }
    check(captureCenter(MIN_FREQUENCY) == MIN_FREQUENCY)
    val port = freeLoopbackPort()
    ServerSocket(port, 1, InetAddress.getByName("127.0.0.1")).close()
    return "endereço, porta livre, taxa, centro e ganho automático no formato do driver"
}

private fun checkFailures(): String {
    val known = listOf(3, -3, -6, 6, 9, 10).map { driverFailure(it, "raw") }
    check(known.toSet().size == known.size && known.none { "raw" in it })
    check(driverFailure(-4, null) == driverFailure(3, null) && driverFailure(2, null) == driverFailure(-3, null))
    check("OTG" in driverFailure(3, null))
    check(driverFailure(7, "Unknown error").endsWith("Unknown error") && "7" in driverFailure(7, " "))
    check("fechado" in driverFailure(null, null) && "boom" in driverFailure(null, "boom"))
    return "motivos conhecidos em português e detalhe preservado nos demais"
}

private fun checkSession(): String {
    val received = mutableListOf<Pair<Int, Int>>()
    var audioLevel = 0.0
    DriverFixture { socket, input, output ->
        repeat(4) { received.add(input.next()) }
        val bytes = ByteArray(TRANSFER)
        var sample = 0
        // Transferências de 256 KiB sem ler o socket, como o driver faz.
        val writer = thread(isDaemon = true) {
            runCatching {
                while (true) {
                    for (k in 0 until TRANSFER / 2) {
                        val time = sample++.toDouble() / USB_RATE
                        val envelope = 0.48 * (1 + 0.62 * sin(2 * PI * 1_000 * time))
                        bytes[k * 2] = (127.5 + 128 * envelope * cos(2 * PI * 15_000 * time)).toInt().toByte()
                        bytes[k * 2 + 1] = (127.5 + 128 * envelope * sin(2 * PI * 15_000 * time)).toInt().toByte()
                    }
                    output.write(bytes)
                }
            }
        }
        received.add(input.next())
        socket.close()
        writer.join(1_000)
    }.use { driver ->
        val source = UsbDriverSource(session(driver.port))
        source.open(7_085_000)
        source.tune(14_185_000)
        val i = FloatArray(USB_RATE / 50)
        val q = FloatArray(i.size)
        val audio = FloatArray(AUDIO_RATE / 50)
        val dsp = ChannelDsp(USB_RATE, 15_000, RadioMode.AM)
        repeat(25) {
            source.read(i, q)
            check(dsp.process(i, q, audio) == audio.size)
        }
        audioLevel = sqrt(audio.sumOf { (it * it).toDouble() } / audio.size)
        source.close()
        source.close()
        driver.await()
    }
    check(received == listOf(2 to USB_RATE, 3 to 0, 1 to 7_085_000, 1 to 14_185_000, EXIT to 0)) { received.toString() }
    check(audioLevel > 0.1)
    return "HF e VHF sem amostragem direta, áudio AM recuperado e um único comando de saída com IQ pendente"
}

private fun checkReleaseWithoutOpen(): String {
    DriverFixture { _, input, _ -> check(input.next() == EXIT to 0) }.use { driver ->
        val source = UsbDriverSource(session(driver.port))
        source.close()
        check(runCatching { source.open(100_000_000) }.exceptionOrNull() is IOException)
        driver.await()
    }
    return "sessão cancelada antes de abrir ainda libera o dongle e não volta a conectar"
}

private fun checkBlockedRead(): String {
    var elapsed = 0L
    DriverFixture { _, input, _ ->
        repeat(3) { input.next() }
        check(input.next() == EXIT to 0)
        check(input.read() == -1)
    }.use { driver ->
        val source = UsbDriverSource(session(driver.port))
        source.open(100_000_000)
        val reader = thread(isDaemon = true) { runCatching { source.read(FloatArray(16), FloatArray(16)) } }
        Thread.sleep(40)
        val start = System.nanoTime()
        source.close()
        check(System.nanoTime() - start < 100_000_000) { "close() bloqueou quem chamou." }
        reader.join(1_000)
        elapsed = (System.nanoTime() - start) / 1_000_000
        check(!reader.isAlive)
        driver.await()
    }
    return "leitura bloqueada liberada em $elapsed ms sem prender a interface"
}

private fun checkUnplugged(): String {
    val failures = mutableListOf<Exception>()
    DriverFixture { _, input, output ->
        repeat(3) { input.next() }
        output.write(ByteArray(7))
    }.use { driver ->
        UsbDriverSource(session(driver.port)).use { source ->
            source.open(145_415_000)
            driver.await()
            runCatching { source.read(FloatArray(16), FloatArray(16)) }.onFailure { failures.add(it as Exception) }
        }
    }
    check(failures.single() is EOFException || failures.single() is SocketException)
    val source = UsbDriverSource(session(freeLoopbackPort()))
    val refused = runCatching { source.open(145_415_000) }.exceptionOrNull() as Exception
    check(refused is ConnectException && source.explain(refused) != source.explain(failures.single()))
    for (error in listOf(failures.single(), SocketException(), SocketTimeoutException())) {
        check(source.explain(error)?.contains("desconectado") == true)
    }
    check(source.explain(IOException("outro")) == null)
    source.close()
    return "dongle removido e driver ausente geram orientações diferentes"
}

private fun checkSupportedCommands(): String {
    DriverFixture { _, input, _ ->
        check(input.next() == 1 to 100_000_000 && input.next() == 1 to 101_000_000)
        check(input.read() == -1)
    }.use { driver ->
        val source = UsbDriverSource(session(driver.port, setOf(1)))
        source.open(100_000_000)
        source.tune(101_000_000)
        source.close()
        driver.await()
    }
    return "comandos fora da lista informada pelo driver não são enviados"
}

private fun checkReconnections(): String {
    val cycles = 8
    repeat(cycles) { index ->
        DriverFixture { _, input, output ->
            check(List(3) { input.next() }.last() == 1 to 145_415_000 + index)
            output.write(byteArrayOf(165.toByte(), 92))
            check(input.next() == EXIT to 0)
        }.use { driver ->
            val source = UsbDriverSource(session(driver.port))
            source.open(145_415_000L + index)
            val i = FloatArray(1)
            source.read(i, FloatArray(1))
            check(abs(i[0] - 37.5f / 128) < 1e-6)
            source.close()
            driver.await()
        }
    }
    return "$cycles ciclos de ligar e desligar, cada um com o dongle liberado"
}

private fun checkBuffers(): String {
    val transferMs = TRANSFER / 2 * 1_000.0 / USB_RATE
    UsbDriverSource(session(freeLoopbackPort())).let { source ->
        check(source.rate == USB_RATE)
        check(source.audioBufferMs > 2 * transferMs && source.settleBlocks * 20 > transferMs)
    }
    return "folga de áudio e descarte cobrem transferências USB de ${transferMs.toInt()} ms"
}

fun main() {
    val cases = listOf(
        "Pedido iqsrc://" to ::checkRequest,
        "Falhas do driver" to ::checkFailures,
        "Sessão USB completa" to ::checkSession,
        "Cancelamento antes de abrir" to ::checkReleaseWithoutOpen,
        "Desligar durante a leitura" to ::checkBlockedRead,
        "Dongle removido" to ::checkUnplugged,
        "Comandos aceitos" to ::checkSupportedCommands,
        "Sessões sucessivas" to ::checkReconnections,
        "Folga de buffers" to ::checkBuffers
    )
    for ((name, test) in cases) println("OK | $name | ${test()}")
    println("TOTAL | ${cases.size} cenários passaram")
}

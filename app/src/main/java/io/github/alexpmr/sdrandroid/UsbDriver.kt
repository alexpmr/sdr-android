package io.github.alexpmr.sdrandroid

import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** "SDR driver" da Signalware, que abre o dongle e o serve como rtl_tcp no próprio aparelho. */
internal const val DRIVER_PACKAGE = "marto.rtl_tcp_andro"
internal const val USB_RATE = 960_000
private const val LOOPBACK = "127.0.0.1"
private const val DRIVER_EXIT = 0x7e

/** Sessão que o driver já abriu. [commands] é nulo quando o driver não informa a lista. */
internal class UsbSession(val port: Int, val commands: Set<Int>?, val device: String?)

internal fun freeLoopbackPort(): Int =
    ServerSocket(0, 1, InetAddress.getByName(LOOPBACK)).use { it.localPort }

/** Ganho 0 pede o controle automático do sintonizador. */
internal fun driverUri(port: Int, center: Long): String =
    "iqsrc://-a $LOOPBACK -p $port -s $USB_RATE -f $center -g 0"

/** Códigos de SdrException do driver; os negativos são erros da libusb. */
internal fun driverFailure(code: Int?, detail: String?): String = when (code) {
    -4, -5, 3 -> "Nenhum dongle RTL-SDR encontrado. Confira o cabo OTG e a alimentação. " +
        "Alguns celulares só ligam o OTG pelas configurações do Android."
    -3, 2 -> "O acesso ao dongle USB não foi autorizado. Toque em Ligar e aceite o pedido do Android."
    -6 -> "O dongle está em uso por outro app. Feche-o e tente de novo."
    6 -> "O driver não liberou o dongle. Desconecte e conecte o cabo OTG."
    9 -> "O celular não forneceu energia suficiente ao dongle. Use um hub USB alimentado."
    10 -> "O driver RTL-SDR não é compatível com este aparelho."
    null -> detail?.takeIf(String::isNotBlank)?.let { "O driver RTL-SDR informou: $it" }
        ?: "O driver RTL-SDR foi fechado antes de abrir o dongle."
    else -> "O driver RTL-SDR não abriu o dongle" +
        (detail?.takeIf(String::isNotBlank)?.let { ": $it" } ?: " (código $code).")
}

internal class UsbDriverSource(private val session: UsbSession) :
    RtlTcpSource(Endpoint(LOOPBACK, session.port)) {
    // O driver entrega o IQ em transferências USB de 256 KiB, uma a cada 137 ms nesta taxa.
    override val settleBlocks = 10
    override val audioBufferMs = 320
    private val lock = Any()
    private val closing = AtomicBoolean(false)
    private var connected = false

    override fun open(center: Long) = synchronized(lock) {
        if (closing.get()) throw IOException("Fonte interrompida.")
        connect()
        connected = true
        start(center)
    }

    override fun supports(command: Int) = session.commands?.contains(command) ?: true

    /**
     * O driver só solta o dongle quando um cliente se despede; sem isso ele ficaria esperando uma
     * conexão. Pode ser chamado na thread da interface, por isso a rede fica em outra thread.
     */
    override fun close() {
        if (!closing.compareAndSet(false, true)) return
        thread(name = "PT2VHF-USB-close", isDaemon = true) {
            runCatching {
                synchronized(lock) {
                    if (!connected) connect()
                    command(DRIVER_EXIT, 0)
                }
                // Fechar com IQ ainda não lido gera RST, que pode descartar o comando de saída.
                Thread.sleep(150)
            }
            closeSocket()
        }
    }

    override fun explain(error: Exception): String? = when (error) {
        is ConnectException -> "O driver RTL-SDR não aceitou a conexão. Toque em Ligar de novo."
        is EOFException, is SocketException, is SocketTimeoutException ->
            "O dongle foi desconectado ou o driver parou de enviar IQ. Confira o cabo OTG e toque em Ligar."
        else -> null
    }
}

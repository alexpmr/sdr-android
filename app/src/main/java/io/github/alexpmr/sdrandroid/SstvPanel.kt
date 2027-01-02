package io.github.alexpmr.sdrandroid

import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

internal class SstvPanel(
    private val activity: MainActivity,
    private val isRadioOn: () -> Boolean,
    private val isMicrophoneOn: () -> Boolean,
    private val startRadio: () -> Unit,
    private val stopRadio: () -> Unit
) : LinearLayout(activity) {
    @Volatile private var session: Session? = null
    private var bitmap: Bitmap? = null
    private val status = text("Escolha a entrada de áudio.", 13f)
    private val preview = ImageView(activity).apply {
        visibility = GONE
        scaleType = ImageView.ScaleType.FIT_CENTER
        contentDescription = "Imagem recebida por SSTV"
    }
    private val stopButton = button("Parar") { stop("Recepção SSTV interrompida.") }.apply { isEnabled = false }
    private val saveButton = button("Salvar PNG") { bitmap?.let(activity::saveSstvImage) }.apply { isEnabled = false }

    init {
        orientation = VERTICAL
        visibility = GONE
        background = panelBackground(0xFF101F3C.toInt(), 14)
        setPadding(activity.dp(10), activity.dp(8), activity.dp(10), activity.dp(10))
        addView(text("Recepção SSTV", 16f).apply { setTypeface(typeface, Typeface.BOLD) })
        addView(bar(
            button("Áudio SDR") { listen() },
            button("Microfone") { activity.requestSstvMicrophone() },
            button("Abrir WAV") { activity.selectSstvWav() }
        ))
        addView(status, LayoutParams(-1, -2).apply { topMargin = activity.dp(5) })
        addView(text(
            "A imagem aparece sozinha quando uma transmissão começa. Frequências comuns: 145,800 MHz em NFM (ISS) e " +
                "14,230 MHz em USB. Pelo microfone, aproxime o aparelho do rádio.", 12f
        ).apply { setTextColor(SPLASH_MUTED) })
        addView(preview, LayoutParams(-1, activity.dp(210)).apply { topMargin = activity.dp(8) })
        addView(bar(stopButton, saveButton))
    }

    /** Abre o painel já na escuta, ou o fecha. Devolve se ficou aberto. */
    fun toggle(): Boolean {
        if (visibility == VISIBLE) {
            stop()
            visibility = GONE
            return false
        }
        visibility = VISIBLE
        reveal(this) // O painel fica abaixo da parte visível da tela.
        if (session == null) listen()
        return true
    }

    /** Escuta a fonte escolhida no receptor, ligando-o se preciso. */
    private fun listen() {
        if (isRadioOn()) beginSdr()
        else {
            stop()
            status.text = "Ligando a recepção…"
            startRadio()
        }
    }

    /** O driver USB abre outra tela e interrompe a escuta, que volta aqui quando a recepção começa. */
    fun radioStarted() {
        if (visibility == VISIBLE && session == null) beginSdr()
    }

    fun startMicrophone() {
        if (isMicrophoneOn()) {
            // A análise de áudio já usa o microfone e repassa as mesmas amostras.
            beginSdr()
            return
        }
        stopRadio()
        val job = begin(Input.MIC, "Microfone · iniciando captura…")
        runInput(job) {
            MicrophoneInput().use { input ->
                val decoder = decoder(job, input.rate)
                val samples = FloatArray(input.rate / 25)
                var receivedAudio = false
                while (session === job) {
                    val count = input.read(samples)
                    if (!receivedAudio) {
                        receivedAudio = true
                        post { if (session === job) status.text = "Microfone · aguardando uma imagem…" }
                    }
                    decoder.accept(samples, count)
                }
            }
            null
        }
    }

    fun openWav(uri: Uri) {
        stopRadio()
        val job = begin(Input.WAV, "Arquivo WAV · procurando uma imagem…")
        runInput(job) {
            val input = activity.contentResolver.openInputStream(uri)
                ?: throw IOException("Não foi possível abrir o arquivo.")
            input.use {
                val wav = SstvWav(it)
                val decoder = decoder(job, wav.rate)
                val samples = FloatArray(4096)
                while (session === job) {
                    val count = wav.read(samples)
                    if (count < 0) break
                    decoder.accept(samples, count)
                }
                if (session === job) {
                    decoder.finish()
                    job.frame?.let { publish(job, it) }
                }
            }
            when {
                job.completed > 0 -> "Arquivo concluído · ${job.completed} imagem(ns) completa(s)."
                job.rows > 0 -> "O arquivo terminou com uma imagem parcial."
                else -> "O arquivo terminou sem imagem SSTV reconhecida."
            }
        }
    }

    fun microphoneDenied() {
        if (session?.input != Input.SDR) status.text = "O Android não autorizou o microfone."
    }

    fun acceptRadio(samples: FloatArray, count: Int, frequency: Long, mode: RadioMode, rate: Int = AUDIO_RATE) {
        val job = session?.takeIf { it.input == Input.SDR } ?: return
        if (job.radioDecoder == null || job.frequency != frequency || job.radioMode != mode) {
            job.radioDecoder = decoder(job, rate)
            job.frequency = frequency
            job.radioMode = mode
            post {
                if (session === job) status.text = job.label +
                    (if (job.label == Input.SDR.label) " · ${mhz(frequency, 4)} MHz ${mode.label}" else "") +
                    " · aguardando uma imagem…"
            }
        }
        job.radioDecoder?.accept(samples, count)
    }

    fun isRunning() = session != null

    fun radioStopped(reason: String? = null) {
        val current = session
        if (current?.input == Input.SDR) stop(reason ?: "${current.label} · recepção encerrada.")
        else if (current == null && visibility == VISIBLE) status.text = reason ?: "A recepção está desligada."
    }

    fun stop(message: String = "Recepção SSTV interrompida.") {
        val current = session ?: return
        session = null
        current.worker?.interrupt()
        stopButton.isEnabled = false
        keepScreenOn = false
        status.text = message
    }

    private fun beginSdr() {
        val label = if (isMicrophoneOn()) Input.MIC.label else Input.SDR.label
        begin(Input.SDR, "$label · aguardando uma imagem…", label)
    }

    /** O microfone tem um dono por vez: libera a captura do SSTV antes da análise de áudio. */
    fun releaseMicrophone() {
        if (session?.input == Input.MIC) stop()
    }

    private fun begin(input: Input, message: String, label: String = input.label): Session {
        stop()
        val job = Session(input, label)
        session = job
        stopButton.isEnabled = true
        // Uma imagem leva até dois minutos, e com a tela apagada o Android para a recepção.
        keepScreenOn = true
        status.text = message
        return job
    }

    private fun runInput(job: Session, operation: () -> String?) {
        job.worker = Thread({
            val result = try {
                operation()
            } catch (error: Exception) {
                error.localizedMessage ?: "A entrada de áudio foi interrompida."
            }
            post {
                if (session === job) {
                    session = null
                    stopButton.isEnabled = false
                    keepScreenOn = false
                    if (result != null) status.text = result
                }
            }
        }, "PT2VHF-SSTV-${job.input.name}").apply { start() }
    }

    private fun decoder(job: Session, rate: Int): SstvDecoder = SstvDecoder(rate) { event ->
        if (session === job) {
            when (event) {
                is SstvEvent.Unsupported -> post {
                    if (session === job) status.text = "Modo SSTV VIS ${event.vis} ainda indisponível."
                }
                is SstvEvent.Image -> {
                    job.frame = event
                    job.rows = event.rows
                    if (event.complete) job.completed++
                    val now = SystemClock.uptimeMillis()
                    if (event.rows == 0 || event.complete || now - job.lastUpdate >= 120) {
                        job.lastUpdate = now
                        publish(job, event)
                    }
                }
            }
        }
    }

    private fun publish(job: Session, frame: SstvEvent.Image) {
        if (job.image.getAndSet(frame.copy(pixels = frame.pixels.copyOf())) == null) {
            post {
                val next = job.image.getAndSet(null)
                if (session === job && next != null) paintImage(job.label, next)
            }
        }
    }

    private fun paintImage(label: String, event: SstvEvent.Image) {
        status.text = "$label · ${event.mode.label} · ${event.rows}/${event.mode.height} linhas"
        if (event.rows == 0) return
        val image = Bitmap.createBitmap(event.pixels, event.mode.width, event.mode.height, Bitmap.Config.ARGB_8888)
        bitmap = image
        preview.setImageBitmap(image)
        if (preview.visibility != VISIBLE) {
            preview.visibility = VISIBLE
            reveal(preview)
        }
        saveButton.isEnabled = true
    }

    private fun reveal(view: View) = view.post {
        view.requestRectangleOnScreen(Rect(0, 0, view.width, view.height))
    }

    private fun bar(vararg actions: TextView) = LinearLayout(activity).apply {
        orientation = HORIZONTAL
        for (action in actions) addView(action, LayoutParams(0, activity.dp(44), 1f).apply { marginEnd = activity.dp(4) })
    }

    private fun button(label: String, action: () -> Unit) = text(label, 13f).apply {
        gravity = Gravity.CENTER
        background = panelBackground(0xFF172E4B.toInt(), 9)
        setOnClickListener { action() }
    }

    private fun text(label: String, size: Float) = TextView(activity).apply {
        text = label
        textSize = size
        setTextColor(SPLASH_WHITE)
        setPadding(activity.dp(5), activity.dp(4), activity.dp(5), activity.dp(4))
    }

    private fun panelBackground(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = activity.dp(radius).toFloat()
    }

    private enum class Input(val label: String) { SDR("Áudio SDR"), MIC("Microfone"), WAV("Arquivo WAV") }

    private class Session(val input: Input, val label: String) {
        val image = AtomicReference<SstvEvent.Image?>()
        var worker: Thread? = null
        var radioDecoder: SstvDecoder? = null
        var frequency = Long.MIN_VALUE
        var radioMode: RadioMode? = null
        var lastUpdate = 0L
        var completed = 0
        var rows = 0
        var frame: SstvEvent.Image? = null
    }
}

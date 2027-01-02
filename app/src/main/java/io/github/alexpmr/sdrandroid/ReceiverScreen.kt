package io.github.alexpmr.sdrandroid

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import android.text.InputType
import android.text.method.DigitsKeyListener
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.Closeable
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal class ReceiverScreen(private val activity: MainActivity) : FrameLayout(activity) {
    private val prefs = activity.getSharedPreferences("receiver", Context.MODE_PRIVATE)
    private var tuning = (RadioMode.entries.firstOrNull { it.name == prefs.getString("mode", null) } ?: RadioMode.NFM)
        .let { mode ->
            Tuning(
                frequency = prefs.getLong("frequency", DEMO_PRESETS.first().frequency)
                    .coerceIn(MIN_FREQUENCY, MAX_FREQUENCY),
                mode = mode,
                volume = prefs.getFloat("volume", 0.55f).coerceIn(0f, 1f),
                squelch = prefs.getFloat("squelch", -999f).takeIf { it in -90f..-20f },
                width = savedWidth(mode),
                autoSquelch = prefs.getBoolean("squelch.auto", false)
            )
        }
    private var autoMode = prefs.getBoolean("mode.auto", false)
    /** Sintonia deixada pela última detecção. Ajustes finos em volta dela não refazem a análise. */
    private var detectedAt: Tuning? = null
    private val analyzeMode = Runnable { requestMode() }
    private var chosenStep = prefs.getLong("step", 0).takeIf { it in STEPS }
    private val currentStep get() = chosenStep ?: defaultStep(tuning)
    private var onVfoB = prefs.getBoolean("vfo.b", false)
    private var otherVfo = prefs.getString("vfo.other", null)?.let(Memory::decode)
        ?: Memory("", 146_520_000, RadioMode.NFM)
    private var memories = prefs.getString("memories", null)?.let(Memory::decodeAll) ?: DEFAULT_MEMORIES
    private var endpoint = prefs.getString("tcp.host", null)?.let { Endpoint(it, prefs.getInt("tcp.port", 1234)) }
    private var source = chooseSource(savedSource(), endpoint, activity.sdrConnected())
    private var picked = false
    private val scale get() = if (source == SourceKind.MICROPHONE) SpectrumScale.AUDIO else SpectrumScale.RF
    private var audioMarker = 1_000L
    private var engine: Closeable? = null
    internal var openAudioInput: () -> AudioInput = ::MicrophoneInput
    private var session = 0
    private var iqFile: IqFile? = null
    private var recording: Recording? = null
    private var audioOptions = AudioOptions(
        noise = NoiseReduction.entries.firstOrNull { it.name == prefs.getString("audio.noise", null) } ?: NoiseReduction.OFF,
        notch = prefs.getInt("audio.notch", 0).takeIf { it in NOTCH_RANGE },
        equalizer = EqPreset.entries.firstOrNull { it.name == prefs.getString("audio.eq", null) } ?: EqPreset.FLAT
    )
    private var scanning = false
    private var bandScan: BandScan? = null
    private var stopOnSignal = prefs.getBoolean("scan.stop", true)
    private var lastFrame: RadioFrame? = null
    private var scanUpdated = 0L
    private var displayedHits = emptyList<Pair<ScanHit, Int>>()
    private val audioManager = activity.getSystemService(AudioManager::class.java)
    private val audioFocus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
        .setOnAudioFocusChangeListener { focus ->
            if (focus < 0 && engine != null) stop("Áudio interrompido pelo Android.")
        }
        .build()

    private val plot = SpectrumView(activity, ::updateZoom, ::moveCapture, ::showLevels) { moveTo(it) }
    private val title = label(getString(R.string.app_name), 19f, SPLASH_WHITE, true)
    private val status = label("DESLIGADO", 11f, SPLASH_MUTED, true)
    private val sourceButton = control("") { showSourcePicker() }
    private val powerButton = control("Ligar", primary = true) {
        if (engine == null) start() else stop()
    }
    private val message = label("", 13f, SPLASH_MUTED).apply { visibility = GONE }
    val sstv = SstvPanel(
        activity, { engine != null }, { engine is AudioEngine }, { start() }, { stop() }
    )
    private val frequency = label("", 34f, SPLASH_WHITE, true).apply {
        gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        maxLines = 1
        setAutoSizeTextTypeUniformWithConfiguration(17, 34, 1, TypedValue.COMPLEX_UNIT_SP)
        background = RippleDrawable(ColorStateList.valueOf(RIPPLE), null, rounded(PANEL, 12))
        setOnClickListener { showFrequencyInput() }
    }
    private val signal = label("", 12f, SPLASH_MUTED).apply { gravity = Gravity.CENTER }
    private val squelch = control("Squelch") { showSquelchPicker() }
    private val zoomButton = compact { resetZoom() }.apply {
        text = "Zoom 1×"
        contentDescription = "Restaurar zoom do espectro"
    }
    private val scanButton = compact { toggleScanner() }.apply { text = "Scanner" }
    private val autoButton = compact { autoTune() }
    private val colorsButton = compact { toggleColors() }.apply {
        text = "Cores"
        contentDescription = "Cores, brilho e contraste do waterfall"
    }
    private val scanStatus = label("", 13f, SPLASH_MUTED)
    private val scanHits = row { }
    private val scanStop = compact { toggleStopOnSignal() }
    private val scanNext = compact { nextSignal() }
    private val scanIgnore = compact { ignoreSignal() }.apply {
        text = "Ignorar"
        contentDescription = "Não parar mais neste sinal durante a varredura"
    }
    private val scanOptions = row {
        addView(scanStop, LinearLayout.LayoutParams(0, dp(41), 1.5f))
        addView(scanIgnore, LinearLayout.LayoutParams(0, dp(41), 0.9f).apply { marginStart = dp(5) })
        addView(scanNext, LinearLayout.LayoutParams(0, dp(41), 1.3f).apply { marginStart = dp(5) })
    }
    private val scanPanel = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        visibility = GONE
        addView(scanStatus)
        addView(HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            addView(scanHits)
        }, spaced(5))
        addView(scanOptions, spaced(5))
    }
    private val paletteButtons = WaterfallPalette.entries.associateWith { palette ->
        control(palette.label) { selectPalette(palette) }
    }
    private val autoLevels = control("Automático") { setLevels(null) }.apply {
        contentDescription = "Brilho e contraste automáticos"
    }
    private val brightness = slider("Brilho do waterfall", 0) { setLevels(WaterfallLevels.of(it, contrast.progress)) }
    private val contrast: SeekBar = slider("Contraste do waterfall", 0) { setLevels(WaterfallLevels.of(brightness.progress, it)) }
    private val colorsPanel = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        visibility = GONE
        addView(horizontalScroll {
            for (button in paletteButtons.values) {
                addView(button, LinearLayout.LayoutParams(-2, dp(41)).apply { marginEnd = dp(5) })
            }
        })
        addView(row {
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                for ((name, bar) in listOf("Brilho" to brightness, "Contraste" to contrast)) {
                    addView(row {
                        addView(label(name, 13f, SPLASH_MUTED), LinearLayout.LayoutParams(dp(66), -2))
                        addView(bar, LinearLayout.LayoutParams(0, dp(38), 1f))
                    })
                }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(autoLevels, LinearLayout.LayoutParams(-2, dp(42)).apply { marginStart = dp(8) })
        }, spaced(5))
    }
    private val modeButtons = RadioMode.entries.associateWith { mode ->
        control(mode.label) { chooseMode(mode) }
    }
    private val autoModeButton = control("AUTO") { startAutoMode() }
    private val modes = horizontalScroll {
        addView(autoModeButton, LinearLayout.LayoutParams(-2, dp(41)).apply { marginEnd = dp(5) })
        for (button in modeButtons.values) {
            addView(button, LinearLayout.LayoutParams(-2, dp(41)).apply { marginEnd = dp(5) })
        }
    }
    private val bandButtons = BANDS.associateWith { band -> control(band.name) { selectBand(band) } }
    private val bands = horizontalScroll {
        for (button in bandButtons.values) {
            addView(button, LinearLayout.LayoutParams(-2, dp(41)).apply { marginEnd = dp(5) })
        }
    }
    private var shownBand: Band? = null
    private val vfoButton = compact { swapVfo() }
    private val widthButton = compact { showWidthPicker() }
    private val stepButton = compact { showStepPicker() }
    private val tunerOptions = row {
        addView(vfoButton, LinearLayout.LayoutParams(0, dp(41), 0.7f))
        addView(widthButton, LinearLayout.LayoutParams(0, dp(41), 1.2f).apply { marginStart = dp(5) })
        addView(stepButton, LinearLayout.LayoutParams(0, dp(41), 1.2f).apply { marginStart = dp(5) })
    }
    private val memoryButton = compact { showMemories() }.apply { text = "Memórias" }
    private val recordButton = compact { toggleRecording() }.apply { text = "Gravar" }
    private val sstvButton = compact { toggleSstv() }.apply { text = "SSTV RX" }
    private val decoderButton = compact { toggleDecoders() }.apply { text = "Decodificar" }
    private val decoders = DecoderPanel(activity, { text, action -> control(text, action = action) }) {
        recall(145_570_000, RadioMode.NFM)
    }
    private val noiseButton = compact { showNoisePicker() }
    private val notchButton = compact { showNotchInput() }
    private val equalizerButton = compact { showEqualizerPicker() }
    private val audioTools = row {
        addView(noiseButton, LinearLayout.LayoutParams(0, dp(41), 1f))
        addView(notchButton, LinearLayout.LayoutParams(0, dp(41), 1f).apply { marginStart = dp(5) })
        addView(equalizerButton, LinearLayout.LayoutParams(0, dp(41), 1f).apply { marginStart = dp(5) })
    }
    private val volume = row {
        addView(label("Volume", 13f, SPLASH_MUTED))
        addView(
            slider("Volume do receptor", (tuning.volume * 100).roundToInt()) {
                changeTuning(tuning.copy(volume = it / 100f))
            }, LinearLayout.LayoutParams(0, dp(38), 1f)
        )
    }
    private var player: WavIqSource? = null
    private var dragging = false
    private val playButton = compact { togglePlayback() }
    private val loopButton = compact { toggleLoop() }.apply { text = "Repetir" }
    private val timelineText = label("", 13f, SPLASH_MUTED).apply { gravity = Gravity.CENTER }
    private val timelineBar = SeekBar(activity).apply {
        max = TIMELINE
        contentDescription = "Posição na gravação"
        progressTintList = ColorStateList.valueOf(ACCENT)
        thumbTintList = ColorStateList.valueOf(ACCENT)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(view: SeekBar, value: Int, fromUser: Boolean) {
                val total = player?.total ?: return
                if (!fromUser) return
                // Leitores de tela mudam a posição sem arrastar.
                if (dragging) showTime(value * total / TIMELINE) else seekTo(value * total / TIMELINE)
            }
            override fun onStartTrackingTouch(view: SeekBar) { dragging = true }
            override fun onStopTrackingTouch(view: SeekBar) {
                dragging = false
                player?.total?.let { seekTo(view.progress * it / TIMELINE) }
            }
        })
    }
    private val timeline = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        visibility = GONE
        addView(timelineText)
        addView(timelineBar, LinearLayout.LayoutParams(-1, dp(38)))
        addView(row {
            addView(compact { skip(-10) }.apply { text = "−10 s" }, LinearLayout.LayoutParams(0, dp(41), 1f))
            addView(playButton, LinearLayout.LayoutParams(0, dp(41), 1f).apply { marginStart = dp(5) })
            addView(compact { skip(10) }.apply { text = "+10 s" }, LinearLayout.LayoutParams(0, dp(41), 1f).apply { marginStart = dp(5) })
            addView(loopButton, LinearLayout.LayoutParams(0, dp(41), 1f).apply { marginStart = dp(5) })
        })
    }
    private val presets = horizontalScroll {
        for (preset in DEMO_PRESETS) {
            addView(control(preset.name) {
                recall(preset.frequency, preset.mode)
            }, LinearLayout.LayoutParams(-2, dp(42)).apply { marginEnd = dp(6) })
        }
    }
    private val presetsTitle = label("Sinais do simulador", 13f, SPLASH_MUTED)

    init {
        setBackgroundResource(R.color.launch_background)
        applySystemBarPadding()
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(18))
        }
        val scroll = ScrollView(activity).apply {
            addView(content, FrameLayout.LayoutParams(-1, -2))
        }
        addView(scroll, LayoutParams(-1, -1))

        content.addView(row {
            addView(title, LinearLayout.LayoutParams(0, -2, 1f))
            addView(status)
            addView(control("✕") { activity.confirmExit() }.apply { contentDescription = "Fechar o app" },
                LinearLayout.LayoutParams(dp(44), dp(42)).apply { marginStart = dp(10) })
        })
        content.addView(row {
            addView(sourceButton, LinearLayout.LayoutParams(0, dp(46), 1f))
            addView(powerButton, LinearLayout.LayoutParams(dp(108), dp(46)).apply { marginStart = dp(8) })
        }, spaced(13))
        content.addView(message, spaced(8))

        val tuner = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(PANEL, 15)
            setPadding(dp(8), dp(5), dp(8), dp(7))
            addView(row {
                addView(control("−") { step(-1) }.apply { contentDescription = "Diminuir frequência" },
                    LinearLayout.LayoutParams(dp(44), dp(48)))
                addView(frequency, LinearLayout.LayoutParams(0, dp(58), 1f))
                addView(control("+") { step(1) }.apply { contentDescription = "Aumentar frequência" },
                    LinearLayout.LayoutParams(dp(44), dp(48)))
            })
            addView(signal, spaced(1))
            addView(bands, spaced(7))
            addView(modes, spaced(5))
        }
        content.addView(tuner, spaced(13))

        val plotHeight = (resources.configuration.screenHeightDp * 0.36).roundToInt().coerceIn(218, 350)
        content.addView(plot, LinearLayout.LayoutParams(-1, dp(plotHeight)).apply { topMargin = dp(12) })
        content.addView(row {
            for (control in listOf(zoomButton, scanButton, autoButton, colorsButton)) {
                addView(control, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(5) })
            }
        }, spaced(8))
        content.addView(timeline, spaced(8))
        content.addView(colorsPanel, spaced(7))
        content.addView(scanPanel, spaced(7))

        content.addView(tunerOptions, spaced(8))
        content.addView(row {
            addView(volume, LinearLayout.LayoutParams(0, -2, 1f))
            addView(squelch, LinearLayout.LayoutParams(-2, dp(42)).apply { marginStart = dp(8) })
        }, spaced(8))
        content.addView(audioTools, spaced(8))
        content.addView(row {
            addView(sstvButton, LinearLayout.LayoutParams(0, dp(42), 1f))
            for (button in listOf(decoderButton, memoryButton, recordButton)) {
                addView(button, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginStart = dp(5) })
            }
        }, spaced(8))
        content.addView(decoders, spaced(7))
        content.addView(sstv, spaced(7))
        content.addView(presetsTitle, spaced(11))
        content.addView(presets, spaced(5))
        content.addView(control("Política de privacidade") {
            if (!activity.openLink(PRIVACY_URL)) showMessage("Leia a política em $PRIVACY_URL")
        }, spaced(18))
        updateSource()
        updateTuner()
        updateAudioTools()
        // Só depois de medidas as bandas têm posição para rolar até a atual.
        bands.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) showBand()
        }
    }

    fun isBusy() = engine != null || sstv.isRunning()

    fun stop(reason: String? = null) {
        session++ // Descarta também um arquivo que ainda esteja abrindo.
        val running = engine ?: return
        recording?.wav?.close()
        engine = null
        player = null
        dragging = false
        timeline.visibility = GONE
        removeCallbacks(analyzeMode)
        running.close()
        sstv.radioStopped(reason)
        audioManager.abandonAudioFocusRequest(audioFocus)
        plot.clear()
        lastFrame = null
        setScanner(false)
        scanPanel.visibility = GONE
        signal.text = levelText(null)
        status.text = "DESLIGADO"
        status.setTextColor(SPLASH_MUTED)
        powerButton.text = "Ligar"
        showMessage(reason)
    }

    private fun start() {
        when (source) {
            SourceKind.MICROPHONE -> activity.requestSourceMicrophone()
            SourceKind.SIMULATOR -> receive(SimulatorSource())
            SourceKind.RTL_TCP -> endpoint?.let { receive(RtlTcpSource(it)) }
            SourceKind.FILE -> iqFile?.let(::playFile)
            SourceKind.USB -> {
                status.text = "ABRINDO USB"
                status.setTextColor(ACCENT)
                showMessage(null)
                activity.requestUsb(captureCenter(tuning.frequency))
            }
        }
    }

    fun microphoneDenied() = notStarted(
        "Sem a permissão do microfone não há áudio para analisar. Libere-a nas configurações do app no Android ou escolha outra fonte."
    )

    /** O aviso fica no alto da tela; quem abriu o SSTV está vendo o painel, mais abaixo. */
    private fun notStarted(reason: String?) {
        showMessage(reason)
        sstv.radioStopped(reason)
    }

    fun analyzeMicrophone() {
        if (engine != null || source != SourceKind.MICROPHONE) return
        sstv.releaseMicrophone()
        val token = ++session
        var warned = false
        val show = frameSink(token)
        val analyzer = AudioEngine(
            openAudioInput,
            onConnected = { connected(token, "ANALISANDO") },
            onFrame = { frame, muted ->
                if (muted != warned) {
                    warned = muted
                    activity.runOnUiThread {
                        if (session == token) showMessage(
                            if (muted) "O microfone só está entregando silêncio. Confira se o Android ou outro app o bloqueou." else null
                        )
                    }
                }
                show(frame)
            },
            onError = { error -> activity.runOnUiThread { if (session == token) stop(error) } },
            onAudio = { samples, count, rate ->
                sstv.acceptRadio(samples, count, 0, RadioMode.NFM, rate)
                decoders.accept(samples, count, 0, rate)
            }
        )
        opened(analyzer)
        analyzer.start()
    }

    fun usbOpened(opened: UsbSession) {
        stop()
        if (receive(UsbDriverSource(opened))) showMessage(opened.device?.let { "Dongle: $it" })
    }

    fun usbFailed(reason: String?) {
        status.text = "DESLIGADO"
        status.setTextColor(SPLASH_MUTED)
        notStarted(reason)
    }

    private fun receive(source: IqSource): Boolean {
        if (audioManager.requestAudioFocus(audioFocus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            source.close()
            status.text = "DESLIGADO"
            status.setTextColor(SPLASH_MUTED)
            notStarted("O Android não liberou a saída de áudio.")
            return false
        }
        val token = ++session
        val receiver = ReceiverEngine(
            source, tuning,
            onConnected = { connected(token, "RECEBENDO") },
            onFrame = frameSink(token),
            onError = { error -> activity.runOnUiThread { if (session == token) stop(error) } },
            onAudio = { samples, count, frequency, mode ->
                sstv.acceptRadio(samples, count, frequency, mode)
                decoders.accept(samples, count, frequency, AUDIO_RATE)
            }
        )
        receiver.audioOptions = audioOptions
        opened(receiver)
        receiver.start()
        return true
    }

    private fun opened(started: Closeable) {
        engine = started
        status.text = "CONECTANDO"
        status.setTextColor(ACCENT)
        powerButton.text = "Desligar"
        showMessage(null)
    }

    private fun connected(token: Int, text: String) = activity.runOnUiThread {
        if (session == token) {
            status.text = text
            status.setTextColor(ACCENT)
            sstv.radioStarted()
            detectedAt = null
            scheduleMode()
        }
    }

    /** Entrega à interface só o quadro mais recente, para não acumular desenho atrasado. */
    private fun frameSink(token: Int): (RadioFrame) -> Unit {
        val pending = AtomicReference<RadioFrame?>()
        return { frame ->
            if (pending.getAndSet(frame) == null) {
                activity.runOnUiThread {
                    val latest = pending.getAndSet(null)
                    if (session == token && latest != null) {
                        lastFrame = latest
                        plot.render(latest)
                        advanceScan(latest)
                        refreshScanner()
                        val level = levelText(latest)
                        if (signal.text.toString() != level) signal.text = level
                        updateRecording()
                        updateTimeline()
                    }
                }
            }
        }
    }

    private fun levelText(frame: RadioFrame?): String {
        val level = "${frame?.levelDb?.roundToInt() ?: "—"} dBFS"
        if (scale == SpectrumScale.RF) {
            if (bandScan?.let { it.listening == null } == true) return "Nível RF  ·  procurando sinais"
            if (frame?.tuned == false && source == SourceKind.FILE) return "VFO fora da gravação. Toque em Zoom para voltar a ela"
            if (frame?.tuned == false) return "VFO fora da faixa recebida. Toque em Zoom para voltar a ele"
            return "Nível RF  ·  $level" + if (frame?.squelchOpen == false) "  ·  silenciado" else ""
        }
        return "Áudio  ·  $level" +
            (frame?.takeIf { it.levelDb > -100 }?.let { "  ·  pico ${scale.label(AudioAnalyzer.peak(it))}" }.orEmpty())
    }

    private fun showSourcePicker() {
        AlertDialog.Builder(activity).setTitle("Fonte de sinal")
            .setItems(arrayOf("Microfone (áudio)", "RTL-SDR por USB (OTG)", "Servidor rtl_tcp", "Arquivo WAV IQ", "Simulador")) { _, selected ->
                when (selected) {
                    0 -> selectSource(SourceKind.MICROPHONE)
                    1 -> selectSource(SourceKind.USB)
                    2 -> showEndpointInput()
                    3 -> activity.selectIqWav()
                    else -> selectSource(SourceKind.SIMULATOR)
                }
            }.show()
    }

    /** Escolha feita pelo usuário. Até a 0.5.0 só a do dongle USB ficava salva. */
    private fun savedSource(): SourceKind? =
        SourceKind.entries.firstOrNull { it.name == prefs.getString("source", null) }
            ?: SourceKind.USB.takeIf { prefs.getBoolean("usb", false) }

    /** Reavalia a fonte inicial ao voltar ao app, por exemplo depois de conectar o dongle. */
    fun refreshDefaultSource() {
        if (engine != null || picked) return
        val current = chooseSource(savedSource(), endpoint, activity.sdrConnected())
        if (current == source) return
        source = current
        updateSource()
        updateTuner()
    }

    private fun selectSource(value: SourceKind) {
        stop()
        picked = true
        source = value
        // O acesso ao arquivo termina com o app, por isso ele não é a fonte da próxima abertura.
        if (value != SourceKind.FILE) prefs.edit().putString("source", value.name).apply()
        updateSource()
        updateTuner()
        showMessage(when (value) {
            SourceKind.MICROPHONE -> "Toque em Ligar para ver o espectro do som captado. O áudio não é gravado nem reproduzido."
            SourceKind.USB -> "Conecte o dongle com um cabo OTG e toque em Ligar."
            SourceKind.RTL_TCP -> endpoint?.let { "${it.host}  ·  porta ${it.port}" }
            SourceKind.FILE -> iqFile?.let { "${it.name}\nCentro em ${mhz(it.center, 4)} MHz. Toque em Ligar para reproduzir." }
            SourceKind.SIMULATOR -> null
        })
    }

    fun openIq(uri: Uri, name: String = displayName(uri)) {
        val center = centerFromName(name)
        if (center != null) selectFile(IqFile(uri, name, center))
        else askFrequency("Frequência central em MHz", "Abrir", tuning.frequency) { selectFile(IqFile(uri, name, it)) }
    }

    private fun displayName(uri: Uri): String = runCatching {
        activity.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment ?: "Arquivo IQ"

    private fun selectFile(file: IqFile) {
        iqFile = file
        selectSource(SourceKind.FILE)
    }

    private fun playFile(file: IqFile) {
        val token = ++session
        status.text = "ABRINDO"
        status.setTextColor(ACCENT)
        showMessage(null)
        Thread({
            val opened = runCatching {
                WavIqSource(file.center, loop = prefs.getBoolean("file.loop", true)) {
                    activity.contentResolver.openInputStream(file.uri) ?: throw IOException("arquivo indisponível.")
                }
            }
            activity.runOnUiThread {
                val wav = opened.getOrNull()
                if (session != token || wav == null) {
                    wav?.close()
                    if (engine == null) {
                        status.text = "DESLIGADO"
                        status.setTextColor(SPLASH_MUTED)
                    }
                    if (session == token) notStarted(
                        "Não foi possível abrir o arquivo IQ: ${opened.exceptionOrNull()?.localizedMessage ?: "formato inválido"}"
                    )
                } else {
                    val center = wav.fixedCenter
                    if (abs(tuning.frequency - center) > wav.fileRate * 0.46) recall(center + file.offset, tuning.mode)
                    if (receive(wav)) {
                        player = wav
                        timeline.visibility = VISIBLE
                        updateTimeline()
                    }
                }
            }
        }, "PT2VHF-IQ-WAV").start()
    }

    private fun togglePlayback() {
        val wav = player ?: return
        wav.pause(!wav.paused)
        updateTimeline()
    }

    private fun toggleLoop() {
        val wav = player ?: return
        wav.loop = !wav.loop
        prefs.edit().putBoolean("file.loop", wav.loop).apply()
        updateTimeline()
    }

    private fun skip(seconds: Int) {
        val wav = player ?: return
        seekTo(wav.position + seconds.toLong() * wav.fileRate)
    }

    private fun seekTo(frame: Long) {
        player?.seek(frame)
        updateTimeline()
    }

    private fun updateTimeline() {
        val wav = player ?: return
        val total = wav.total
        // Um arquivo sem duração conhecida toca, mas não tem linha do tempo.
        timelineBar.visibility = if (total == null) GONE else VISIBLE
        val play = if (wav.paused) "▶ Continuar" else "Pausar"
        if (playButton.text.toString() != play) playButton.text = play
        highlight(loopButton, wav.loop)
        loopButton.contentDescription = if (wav.loop) "Repetir ligado" else "Repetir desligado"
        if (dragging) return
        if (total != null && total > 0) timelineBar.progress = (wav.position * TIMELINE / total).toInt()
        showTime(wav.position)
    }

    private fun showTime(frame: Long) {
        val wav = player ?: return
        fun clock(frames: Long) = (frames / wav.fileRate).let {
            String.format(Locale.ROOT, "%d:%02d:%02d", it / 3600, it / 60 % 60, it % 60)
        }
        val time = wav.timeAt(frame)?.let {
            SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.ROOT).format(Date(it)) + "  ·  "
        }.orEmpty()
        val text = time + clock(frame) + wav.total?.let { " / ${clock(it)}" }.orEmpty()
        if (timelineText.text.toString() != text) timelineText.text = text
    }

    private fun toggleRecording() {
        val current = recording
        if (current != null) {
            current.wav.close()
            return
        }
        val receiver = engine as? ReceiverEngine
        if (receiver == null) {
            showMessage("Ligue a recepção para gravar.")
            return
        }
        if (source == SourceKind.FILE) {
            record(iq = false)
            return
        }
        val room = maxOf(RecordingFile.room(activity), 0)
        fun size(bytesPerSecond: Int): String {
            val minutes = room / bytesPerSecond / 60
            return "cerca de ${(bytesPerSecond * 60 / 1e6).roundToInt()} MB por minuto\nCabem " +
                if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"
        }
        AlertDialog.Builder(activity).setTitle("O que gravar?")
            .setItems(arrayOf(
                "Áudio\nWAV, ${size(AUDIO_RATE * 2)}",
                "IQ, toda a faixa recebida\n8 bits, como no RTL-SDR, ${size(receiver.rate * 2)}",
                "IQ em 16 bits\n${size(receiver.rate * 4)}"
            )) { _, which -> record(iq = which > 0, bits = if (which == 1) 8 else 16) }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun record(iq: Boolean, bits: Int = 16) {
        val receiver = engine as? ReceiverEngine ?: return
        val center = if (iq) lastFrame?.center ?: return else null
        val context = activity.applicationContext
        val room = RecordingFile.room(context)
        if (room <= 0) {
            showMessage("Não há espaço livre para gravar.")
            return
        }
        val file = runCatching {
            RecordingFile.create(context, RecordingFile.name(if (iq) "IQ" else "Audio", center ?: tuning.frequency))
        }.getOrElse {
            showMessage("A gravação não começou: ${it.localizedMessage ?: "armazenamento indisponível"}")
            return
        }
        val wav = WavRecorder(
            file.channel, if (iq) receiver.rate else AUDIO_RATE, if (iq) 2 else 1,
            if (iq) room else minOf(room, WavRecorder.MAX_BYTES), bits
        ) { problem ->
            file.finish()
            activity.runOnUiThread { recorded("${problem?.let { "$it " }.orEmpty()}Gravação salva em ${file.location}") }
        }
        val started = Recording(wav, iq)
        recording = started
        receiver.recording = started
        // Com a tela apagada, o Android para a recepção.
        keepScreenOn = true
        highlight(recordButton, true)
        showMessage(null)
        updateRecording()
    }

    private fun recorded(text: String) {
        recording = null
        (engine as? ReceiverEngine)?.recording = null
        keepScreenOn = false
        highlight(recordButton, false)
        recordButton.text = "Gravar"
        recordButton.contentDescription = "Gravar"
        if (activity.hasWindowFocus()) showMessage(text)
        else Toast.makeText(activity.applicationContext, text, Toast.LENGTH_LONG).show()
    }

    private fun updateRecording() {
        val seconds = recording?.wav?.seconds ?: return
        val text = String.format(Locale.ROOT, "■ %d:%02d", seconds / 60, seconds % 60)
        if (recordButton.text.toString() == text) return
        recordButton.text = text
        recordButton.contentDescription = "Parar a gravação"
    }

    private fun toggleSstv() {
        highlight(sstvButton, sstv.toggle())
    }

    private fun toggleDecoders() {
        val open = decoders.toggle()
        highlight(decoderButton, open)
        updateDecoders()
        if (open) decoders.post {
            decoders.requestRectangleOnScreen(Rect(0, 0, decoders.width, decoders.height))
        }
    }

    private fun updateDecoders() {
        decoders.tuneButton.visibility = if (scale == SpectrumScale.RF) VISIBLE else GONE
        decoders.setHint(when {
            scale == SpectrumScale.AUDIO -> "Aproxime o microfone do alto-falante do rádio."
            tuning.mode == RadioMode.NFM -> "Procurando em ${mhz(tuning.frequency, 4)} MHz, mesmo com o squelch fechado."
            else -> "Use o modo NFM para APRS, DTMF e CTCSS."
        })
    }

    private fun setAudioOptions(value: AudioOptions) {
        audioOptions = value
        (engine as? ReceiverEngine)?.audioOptions = value
        prefs.edit().putString("audio.noise", value.noise.name).putInt("audio.notch", value.notch ?: 0)
            .putString("audio.eq", value.equalizer.name).apply()
        updateAudioTools()
    }

    private fun updateAudioTools() {
        noiseButton.text = if (audioOptions.noise == NoiseReduction.OFF) "Ruído" else "Ruído ${audioOptions.noise.label.lowercase()}"
        noiseButton.contentDescription = "Redução de ruído ${audioOptions.noise.label.lowercase()}"
        notchButton.text = audioOptions.notch?.let { "Notch $it Hz" } ?: "Notch"
        notchButton.contentDescription = audioOptions.notch?.let { "Notch em $it Hz" } ?: "Notch desligado"
        val flat = audioOptions.equalizer == EqPreset.FLAT
        equalizerButton.text = if (flat) "Equalizador" else audioOptions.equalizer.label
        equalizerButton.contentDescription = "Equalizador ${audioOptions.equalizer.label}"
        highlight(noiseButton, audioOptions.noise != NoiseReduction.OFF)
        highlight(notchButton, audioOptions.notch != null)
        highlight(equalizerButton, !flat)
    }

    private fun showNoisePicker() {
        AlertDialog.Builder(activity).setTitle("Redução de ruído")
            .setSingleChoiceItems(NoiseReduction.entries.map { it.label }.toTypedArray(), audioOptions.noise.ordinal) { dialog, which ->
                setAudioOptions(audioOptions.copy(noise = NoiseReduction.entries[which]))
                dialog.dismiss()
            }.setNegativeButton("Cancelar", null).show()
    }

    private fun showEqualizerPicker() {
        AlertDialog.Builder(activity).setTitle("Equalizador")
            .setSingleChoiceItems(EqPreset.entries.map { it.label }.toTypedArray(), audioOptions.equalizer.ordinal) { dialog, which ->
                setAudioOptions(audioOptions.copy(equalizer = EqPreset.entries[which]))
                dialog.dismiss()
            }.setNegativeButton("Cancelar", null).show()
    }

    private fun showNotchInput() {
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText((audioOptions.notch ?: 1_000).toString())
            setSelectAllOnFocus(true)
            isSingleLine = true
            hint = "Ex. 1000"
        }
        val dialog = AlertDialog.Builder(activity).setTitle("Tom a remover, em Hz").setView(padded(input))
            .setNegativeButton("Cancelar", null)
            .setNeutralButton("Desligar") { _, _ -> setAudioOptions(audioOptions.copy(notch = null)) }
            .setPositiveButton("Aplicar", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val tone = input.text.toString().toIntOrNull()?.takeIf { it in NOTCH_RANGE }
                if (tone == null) input.error = "Informe um tom entre ${NOTCH_RANGE.first} e ${NOTCH_RANGE.last} Hz."
                else {
                    setAudioOptions(audioOptions.copy(notch = tone))
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    private fun padded(view: View) = FrameLayout(activity).apply {
        setPadding(dp(24), 0, dp(24), 0)
        addView(view, LayoutParams(-1, -2))
    }

    private fun askFrequency(title: String, action: String, initial: Long, onChosen: (Long) -> Unit) {
        val input = EditText(activity).apply {
            keyListener = DigitsKeyListener.getInstance("0123456789.,")
            setRawInputType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
            setText(mhz(initial))
            setSelectAllOnFocus(true)
            isSingleLine = true
        }
        val dialog = AlertDialog.Builder(activity).setTitle(title).setView(padded(input))
            .setNegativeButton("Cancelar", null).setPositiveButton(action, null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = parseFrequencyMhz(input.text.toString())
                if (value == null) input.error = "Informe uma frequência entre 0,1 e 2.000 MHz."
                else {
                    dialog.dismiss()
                    onChosen(value)
                }
            }
        }
        dialog.show()
    }

    private fun updateSource() {
        sourceButton.text = when (source) {
            SourceKind.MICROPHONE -> "Microfone  ▾"
            SourceKind.SIMULATOR -> "Simulador  ▾"
            SourceKind.USB -> "RTL-SDR USB  ▾"
            SourceKind.RTL_TCP -> "rtl_tcp  ▾"
            SourceKind.FILE -> "Arquivo IQ  ▾"
        }
        presetsTitle.visibility = if (source == SourceKind.SIMULATOR) VISIBLE else GONE
        presets.visibility = presetsTitle.visibility
        val radio = if (scale == SpectrumScale.RF) VISIBLE else GONE
        for (view in listOf(bands, modes, tunerOptions, audioTools, memoryButton, recordButton, squelch, volume)) view.visibility = radio
        updateDecoders()
        autoButton.text = if (scale == SpectrumScale.RF) "Auto sintonia" else "Ir ao pico"
        loadColors()
        signal.text = levelText(null)
    }

    private fun showEndpointInput() {
        val fields = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
        }
        val host = EditText(activity).apply {
            hint = "Endereço IP ou nome do servidor"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
            setText(endpoint?.host.orEmpty())
        }
        val port = EditText(activity).apply {
            hint = "Porta"
            inputType = InputType.TYPE_CLASS_NUMBER
            isSingleLine = true
            setText((endpoint?.port ?: 1234).toString())
        }
        fields.addView(host)
        fields.addView(port)
        val dialog = AlertDialog.Builder(activity).setTitle("Servidor rtl_tcp").setView(fields)
            .setNegativeButton("Cancelar", null).setPositiveButton("Selecionar", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val address = host.text.toString().trim().removeSurrounding("[", "]")
                val number = port.text.toString().trim().toIntOrNull()
                if (address.isBlank() || address.length > 253 || address.any { it.isWhitespace() || it == '/' }) {
                    host.error = "Informe um endereço de servidor válido."
                } else if (number == null || number !in 1..65535) {
                    port.error = "Informe uma porta entre 1 e 65535."
                } else {
                    endpoint = Endpoint(address, number)
                    prefs.edit().putString("tcp.host", address).putInt("tcp.port", number).apply()
                    selectSource(SourceKind.RTL_TCP)
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    private fun showFrequencyInput() {
        val audio = scale == SpectrumScale.AUDIO
        val input = EditText(activity).apply {
            keyListener = DigitsKeyListener.getInstance("0123456789.,")
            setRawInputType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
            setText(if (audio) audioMarker.toString() else mhz(tuning.frequency))
            setSelectAllOnFocus(true)
            isSingleLine = true
            hint = if (audio) "Ex. 1000" else "Ex. 145,430"
        }
        val field = FrameLayout(activity).apply {
            setPadding(dp(24), 0, dp(24), 0)
            addView(input, LayoutParams(-1, -2))
        }
        val dialog = AlertDialog.Builder(activity).setTitle("Frequência em ${scale.unit}").setView(field)
            .setNegativeButton("Cancelar", null).setPositiveButton(if (audio) "Marcar" else "Sintonizar", null).create()
        dialog.setOnShowListener {
            input.requestFocus()
            dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val text = input.text.toString()
                val parsed = if (audio) parseAudioHz(text) else parseFrequencyMhz(text)
                if (parsed == null) {
                    input.error = if (audio) "Informe uma frequência entre 0 e 24.000 Hz."
                        else "Informe uma frequência entre 0,1 e 2.000 MHz."
                } else {
                    moveTo(parsed)
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    private fun showSquelchPicker() {
        val thresholds = listOf(null, -75f, -60f, -45f, -30f)
        val options = listOf("Automático") + thresholds.map { if (it == null) "Aberto" else "${it.toInt()} dBFS" }
        val selected = if (tuning.autoSquelch) 0 else thresholds.indexOf(tuning.squelch) + 1
        AlertDialog.Builder(activity).setTitle("Squelch")
            .setSingleChoiceItems(options.toTypedArray(), selected) { dialog, which ->
                changeTuning(tuning.copy(autoSquelch = which == 0, squelch = thresholds.getOrNull(which - 1)))
                dialog.dismiss()
            }.setNegativeButton("Cancelar", null).show()
    }

    private fun step(direction: Int) {
        if (scale == SpectrumScale.AUDIO) moveTo(audioMarker + direction * AUDIO_STEP)
        else moveTo(stepFrequency(tuning.frequency, currentStep, direction))
    }

    /** Sintoniza o rádio ou, na análise de áudio, posiciona o marcador. */
    private fun moveTo(value: Long) {
        val target = value.coerceIn(scale.range)
        if (scale == SpectrumScale.AUDIO) {
            audioMarker = target
            updateTuner()
        } else {
            val mode = modeFor(tuning, target)
            if (mode == tuning.mode) changeTuning(tuning.copy(frequency = target)) else recall(target, mode)
        }
    }

    private fun savedWidth(mode: RadioMode): Int =
        prefs.getInt("width.${mode.name}", mode.defaultWidth).takeIf { it in mode.widths } ?: mode.defaultWidth

    private fun recall(frequency: Long, mode: RadioMode, width: Int = savedWidth(mode)) =
        changeTuning(tuning.copy(frequency = frequency, mode = mode, width = width))

    private fun chooseMode(mode: RadioMode) {
        if (autoMode) {
            autoMode = false
            prefs.edit().putBoolean("mode.auto", false).apply()
            removeCallbacks(analyzeMode)
            (engine as? ReceiverEngine)?.cancelDetection()
            showMessage(null)
        }
        recall(tuning.frequency, mode)
        updateTuner()
    }

    /** Liga o modo Auto ou, se já estiver ligado, analisa o sinal outra vez. */
    private fun startAutoMode() {
        autoMode = true
        detectedAt = null
        prefs.edit().putBoolean("mode.auto", true).apply()
        updateTuner()
        showMessage(
            if (engine is ReceiverEngine) "Auto: analisando o sinal. Sem sinal, o modo atual continua."
            else "Auto ligado. O modo é detectado quando a recepção estiver ligada."
        )
        scheduleMode()
    }

    private fun scheduleMode(delay: Long = 250) {
        removeCallbacks(analyzeMode)
        if (autoMode && detectedAt == null && bandScan == null && engine is ReceiverEngine) postDelayed(analyzeMode, delay)
    }

    private fun requestMode() {
        val receiver = engine as? ReceiverEngine ?: return
        receiver.detectMode { frequency, guess ->
            activity.runOnUiThread {
                if (engine === receiver && autoMode && bandScan == null && detectedAt == null) modeDetected(frequency, guess)
            }
        }
    }

    private fun modeDetected(frequency: Long, guess: ModeGuess?) {
        if (frequency != tuning.frequency) return // A sintonia mudou durante a análise, e outra já foi pedida.
        if (guess == null || !guess.certain) {
            // O sinal pode aparecer depois: continua de olho na frequência.
            scheduleMode(1_000)
            return
        }
        val value = guess.apply(tuning)
        detectedAt = value
        changeTuning(value)
        updateTuner()
        showMessage("Auto: ${guess.mode.label}, ${guess.reason}.")
    }

    private fun current(name: String = "") = Memory(name, tuning.frequency, tuning.mode, tuning.width)

    private fun recall(memory: Memory) =
        recall(memory.frequency, memory.mode, memory.width ?: savedWidth(memory.mode))

    /** Volta à última frequência usada na banda. Tocar na banda atual leva ao ponto de partida dela. */
    private fun selectBand(band: Band) {
        val last = prefs.getString("band.${band.name}", null)?.let(Memory::decode)
            ?.takeIf { it.frequency in band.range && band != bandFor(tuning.frequency) }
        val mode = modeFor(band, last?.mode ?: band.mode)
        recall(if (last?.mode == mode) last else Memory("", last?.frequency ?: band.start, mode))
    }

    private fun swapVfo() {
        val previous = current()
        val next = otherVfo
        otherVfo = previous
        onVfoB = !onVfoB
        prefs.edit().putString("vfo.other", previous.encode()).putBoolean("vfo.b", onVfoB).apply()
        recall(next)
        updateTuner()
    }

    private fun showWidthPicker() {
        val widths = tuning.mode.widths
        AlertDialog.Builder(activity).setTitle("Largura do filtro em ${tuning.mode.label}")
            .setSingleChoiceItems(widths.map { hertz(it.toLong()) }.toTypedArray(), widths.indexOf(tuning.width)) { dialog, which ->
                prefs.edit().putInt("width.${tuning.mode.name}", widths[which]).apply()
                changeTuning(tuning.copy(width = widths[which]))
                dialog.dismiss()
            }.setNegativeButton("Cancelar", null).show()
    }

    private fun showStepPicker() {
        val steps = listOf<Long?>(null) + STEPS
        AlertDialog.Builder(activity).setTitle("Passo de sintonia")
            .setSingleChoiceItems(
                steps.map { if (it == null) "Automático (${hertz(defaultStep(tuning))})" else hertz(it) }.toTypedArray(),
                steps.indexOf(chosenStep)
            ) { dialog, which ->
                chosenStep = steps[which]
                prefs.edit().putLong("step", chosenStep ?: 0).apply()
                updateTuner()
                dialog.dismiss()
            }.setNegativeButton("Cancelar", null).show()
    }

    private fun showMemories() {
        val sorted = memories.sortedBy { it.frequency }
        AlertDialog.Builder(activity).setTitle(if (sorted.isEmpty()) "Nenhuma memória salva" else "Memórias")
            .setItems((listOf("FRS  ›\n${FRS_CHANNELS.size} canais prontos", "CSV do CHIRP  ›\nImportar ou exportar") + sorted.map(::describe)).toTypedArray()) { _, which ->
                when (which) {
                    0 -> showFrsChannels()
                    1 -> showCsvOptions()
                    else -> recall(sorted[which - 2])
                }
            }
            .setPositiveButton("Salvar atual") { _, _ -> showMemoryInput() }
            .setNeutralButton("Excluir") { _, _ -> showMemoryRemoval(sorted) }
            .setNegativeButton("Fechar", null).show()
    }

    private fun showCsvOptions() {
        AlertDialog.Builder(activity).setTitle("CSV do CHIRP")
            .setItems(arrayOf("Importar\nJunta os canais às suas memórias", "Exportar\n${memories.size} memórias")) { _, which ->
                if (which == 0) activity.selectMemoriesCsv() else activity.saveMemoriesCsv()
            }
            .setNegativeButton("Cancelar", null).show()
    }

    fun importMemories(uri: Uri) = inBackground({
        val input = activity.contentResolver.openInputStream(uri) ?: throw IOException("Arquivo indisponível.")
        val bytes = input.use {
            val data = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(16_384)
            while (true) {
                val count = it.read(buffer)
                if (count < 0) break
                data.write(buffer, 0, count)
                if (data.size() > MAX_CSV) throw IOException("O arquivo é grande demais para uma lista de canais.")
            }
            data.toByteArray()
        }
        MemoryCsv.read(String(bytes, Charsets.UTF_8))
    }) { imported ->
        fun key(memory: Memory) = Triple(memory.name, memory.frequency, memory.mode)
        val known = memories.map(::key).toSet()
        val added = imported.distinctBy(::key).filter { key(it) !in known }
        saveMemories(memories + added)
        when {
            imported.isEmpty() -> "O arquivo não tem canais que o app possa sintonizar."
            added.isEmpty() -> "Todos os canais do arquivo já estavam nas memórias."
            added.size == 1 -> "1 memória importada."
            else -> "${added.size} memórias importadas."
        }
    }

    fun exportMemories(uri: Uri) {
        val text = MemoryCsv.write(memories.sortedBy { it.frequency })
        inBackground({
            val output = activity.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Arquivo indisponível.")
            output.use { it.write(text.toByteArray()) }
        }) { "Memórias exportadas." }
    }

    /** Lê ou grava fora da tela e mostra o resultado, ou o motivo da falha. */
    private fun <T> inBackground(work: () -> T, done: (T) -> String) {
        Thread({
            val result = runCatching(work)
            activity.runOnUiThread {
                showMessage(result.fold(done) { it.localizedMessage ?: "O arquivo não pôde ser usado." })
            }
        }, "PT2VHF-arquivo").start()
    }

    private fun describe(memory: Memory) =
        "${memory.name}\n${mhz(memory.frequency, 4)} MHz  ·  ${memory.mode.label}"

    private fun showFrsChannels() {
        AlertDialog.Builder(activity).setTitle("Canais FRS")
            .setItems(FRS_CHANNELS.map(::describe).toTypedArray()) { _, which -> recall(FRS_CHANNELS[which]) }
            .setPositiveButton("Voltar") { _, _ -> showMemories() }
            .setNeutralButton("Varrer") { _, _ -> scanMemories("FRS", FRS_CHANNELS) }
            .setNegativeButton("Fechar", null).show()
    }

    private fun showMemoryInput() {
        val memory = current()
        val input = EditText(activity).apply {
            hint = "Nome da memória"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            isSingleLine = true
        }
        val field = FrameLayout(activity).apply {
            setPadding(dp(24), 0, dp(24), 0)
            addView(input, LayoutParams(-1, -2))
        }
        AlertDialog.Builder(activity).setTitle("Salvar ${mhz(memory.frequency, 4)} MHz em ${memory.mode.label}").setView(field)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Salvar") { _, _ ->
                val name = input.text.toString().trim().ifEmpty { bandFor(memory.frequency)?.name ?: "Sem nome" }
                saveMemories(memories + memory.copy(name = name))
            }.show()
    }

    private fun showMemoryRemoval(listed: List<Memory>) {
        val marked = BooleanArray(listed.size)
        AlertDialog.Builder(activity).setTitle("Excluir memórias")
            .setMultiChoiceItems(
                listed.map { "${it.name}  ·  ${mhz(it.frequency, 4)}" }.toTypedArray(), marked
            ) { _, which, checked -> marked[which] = checked }
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Excluir") { _, _ -> saveMemories(listed.filterIndexed { index, _ -> !marked[index] }) }
            .show()
    }

    private fun saveMemories(value: List<Memory>) {
        memories = value
        prefs.edit().putString("memories", value.joinToString("\n") { it.encode() }).apply()
    }

    private fun changeTuning(value: Tuning, byScanner: Boolean = false) {
        if (value == tuning) return
        val previous = current()
        // Quem sintoniza à mão assume o controle; volume e squelch não interrompem a varredura.
        val retuned = previous != Memory("", value.frequency, value.mode, value.width)
        if (retuned && !byScanner && bandScan != null) setScanner(false)
        tuning = value
        (engine as? ReceiverEngine)?.tuning = value
        prefs.edit().putLong("frequency", value.frequency).putString("mode", value.mode.name)
            .putFloat("volume", value.volume).putFloat("squelch", value.squelch ?: -999f)
            .putBoolean("squelch.auto", value.autoSquelch)
            .apply {
                for (memory in listOf(previous, current())) {
                    bandFor(memory.frequency)?.let { putString("band.${it.name}", memory.encode()) }
                }
            }
            .apply()
        updateTuner()
        if (value.frequency != previous.frequency) {
            val known = detectedAt
            if (known == null || value.mode != known.mode || abs(value.frequency - known.frequency) > known.width / 2) {
                detectedAt = null
                scheduleMode()
            }
        }
    }

    private fun updateTuner() {
        val audio = scale == SpectrumScale.AUDIO
        val display = scale.label(if (audio) audioMarker else tuning.frequency)
        frequency.text = display
        frequency.contentDescription = "Ajustar frequência. $display"
        squelch.text = if (tuning.autoSquelch) "SQL  auto" else tuning.squelch?.let { "SQL  ${it.toInt()}" } ?: "SQL  aberto"
        for ((mode, button) in modeButtons) highlight(button, !autoMode && mode == tuning.mode)
        highlight(autoModeButton, autoMode)
        val auto = if (autoMode) "AUTO · ${tuning.mode.label}" else "AUTO"
        if (autoModeButton.text.toString() != auto) autoModeButton.text = auto
        autoModeButton.contentDescription = if (autoMode) "Modo automático, agora em ${tuning.mode.label}. Tocar para analisar de novo"
            else "Detectar o modo automaticamente"
        val band = bandFor(tuning.frequency)
        for ((option, button) in bandButtons) highlight(button, option == band)
        if (band != shownBand) {
            shownBand = band
            showBand()
        }
        vfoButton.text = if (onVfoB) "VFO B" else "VFO A"
        vfoButton.contentDescription = "${vfoButton.text}. Trocar para ${mhz(otherVfo.frequency, 4)} MHz"
        widthButton.text = "Filtro ${hertz(tuning.width.toLong())}"
        stepButton.text = "Passo ${hertz(currentStep)}"
        if (audio) plot.setMarker(audioMarker, 0..0) { (it / AUDIO_STEP).roundToLong() * AUDIO_STEP }
        else {
            val step = currentStep
            val mode = tuning.mode
            plot.setMarker(tuning.frequency, tuning.passband) { snapFrequency(it, step, mode) }
        }
        updateDecoders()
        refreshScanner(force = true)
    }

    private fun showBand() {
        val button = bandButtons[shownBand] ?: return
        bands.post { bands.smoothScrollTo(button.left - (bands.width - button.width) / 2, 0) }
    }

    private fun updateZoom(zoom: Double) {
        val text = if (zoom < 1.05) "Zoom 1×"
        else "Zoom ${String.format(Locale.forLanguageTag("pt-BR"), "%.1f", zoom)}×"
        if (zoomButton.text.toString() != text) zoomButton.text = text
        refreshScanner()
    }

    private fun resetZoom() {
        plot.resetZoom()
        if (lastFrame?.tuned == false) {
            if (source == SourceKind.FILE) iqFile?.let { recall((lastFrame?.center ?: it.center) + it.offset, tuning.mode) }
            else (engine as? ReceiverEngine)?.moveCenter(captureCenter(tuning.frequency))
        }
    }

    /** O gráfico foi arrastado além do IQ recebido: recebe a outra região, com o VFO onde está. */
    private fun moveCapture(center: Long) {
        if (bandScan != null) setScanner(false)
        (engine as? ReceiverEngine)?.moveCenter(center)
    }

    private fun toggleColors() {
        val open = colorsPanel.visibility != VISIBLE
        colorsPanel.visibility = if (open) VISIBLE else GONE
        highlight(colorsButton, open)
        if (open) colorsPanel.post {
            colorsPanel.requestRectangleOnScreen(Rect(0, 0, colorsPanel.width, colorsPanel.height))
        }
    }

    private fun selectPalette(palette: WaterfallPalette) {
        plot.palette = palette
        prefs.edit().putString("palette", palette.name).apply()
        for ((option, button) in paletteButtons) highlight(button, option == palette)
    }

    /** Nulo liga o ajuste automático. */
    private fun setLevels(value: WaterfallLevels?) {
        plot.autoLevels = value == null
        value?.let { plot.levels = it }
        highlight(autoLevels, value == null)
        prefs.edit().putBoolean("levels.auto.$scale", value == null)
            .putInt("levels.brightness.$scale", brightness.progress)
            .putInt("levels.contrast.$scale", contrast.progress).apply()
    }

    /** O ajuste manual do rádio não serve para o microfone, por isso cada um guarda o seu. */
    private fun loadColors() {
        selectPalette(WaterfallPalette.entries.firstOrNull { it.name == prefs.getString("palette", null) }
            ?: WaterfallPalette.PT2VHF)
        brightness.progress = prefs.getInt("levels.brightness.$scale", 60)
        contrast.progress = prefs.getInt("levels.contrast.$scale", 50)
        setLevels(
            if (prefs.getBoolean("levels.auto.$scale", true)) null
            else WaterfallLevels.of(brightness.progress, contrast.progress)
        )
    }

    private fun showLevels(levels: WaterfallLevels) {
        brightness.progress = levels.brightness
        contrast.progress = levels.contrast
    }

    private fun toggleScanner() {
        when {
            scanning -> setScanner(false)
            engine == null -> showMessage("Ligue a recepção para usar o scanner.")
            engine is ReceiverEngine && source != SourceKind.FILE -> showScanTargets()
            else -> setScanner(true)
        }
    }

    private fun showScanTargets() {
        val band = bandFor(tuning.frequency)
        val receiver = engine as? ReceiverEngine ?: return
        val center = captureCenter(tuning.frequency)
        val reach = (receiver.rate * 0.4).toLong()
        val around = band?.range ?: (center - reach..center + reach)
        val saved = memories.sortedBy { it.frequency }
        val targets = listOf(
            "${if (band == null) "Em volta do VFO" else "Banda ${band.name}"}\n${rangeLabel(around)}" to
                { scanRange(around, tuning) },
            "Faixa de frequências…\nEscolher de X a Y MHz" to { showScanRange() },
            "Memórias salvas\n${if (saved.isEmpty()) "Nenhuma" else "${saved.size} canais"}" to
                { scanMemories("Memórias", saved) },
            "FRS\n${FRS_CHANNELS.size} canais" to { scanMemories("FRS", FRS_CHANNELS) }
        )
        AlertDialog.Builder(activity).setTitle("O que varrer?")
            .setItems(targets.map { it.first }.toTypedArray()) { _, which -> targets[which].second() }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun rangeLabel(range: LongRange) = "${mhz(range.first, 3)} a ${mhz(range.last, 3)} MHz"

    private fun showScanRange() {
        val last = bandFor(tuning.frequency)?.range ?: (tuning.frequency - 500_000..tuning.frequency + 500_000)
        fun field(name: String, value: Long) = EditText(activity).apply {
            keyListener = DigitsKeyListener.getInstance("0123456789.,")
            setRawInputType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
            setText(mhz(value, 3))
            setSelectAllOnFocus(true)
            isSingleLine = true
            hint = name
            contentDescription = "$name, em MHz"
        }
        val from = field("De", prefs.getLong("scan.from", last.first))
        val to = field("Até", prefs.getLong("scan.to", last.last))
        val fields = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(label("De", 13f, SPLASH_MUTED))
            addView(from)
            addView(label("Até", 13f, SPLASH_MUTED))
            addView(to)
        }
        val dialog = AlertDialog.Builder(activity).setTitle("Faixa em MHz").setView(fields)
            .setNegativeButton("Cancelar", null).setPositiveButton("Varrer", null).create()
        dialog.setOnShowListener {
            from.requestFocus()
            dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val low = parseFrequencyMhz(from.text.toString())
                val high = parseFrequencyMhz(to.text.toString())
                when {
                    low == null -> from.error = "Informe uma frequência entre 0,1 e 2.000 MHz."
                    high == null -> to.error = "Informe uma frequência entre 0,1 e 2.000 MHz."
                    high <= low -> to.error = "O fim precisa ser maior que o início."
                    else -> {
                        prefs.edit().putLong("scan.from", low).putLong("scan.to", high).apply()
                        dialog.dismiss()
                        scanRange(low..high)
                    }
                }
            }
        }
        dialog.show()
    }

    /** O modo de uma faixa digitada vem da banda em que ela fica; fora das bandas, FM estreita. */
    private fun scanRange(range: LongRange) {
        val middle = (range.first + range.last) / 2
        val band = bandFor(middle)
        val mode = when {
            band == null -> if (bandFor(tuning.frequency) == null) tuning.mode else modeFor(tuning.copy(mode = RadioMode.NFM), middle)
            band == bandFor(tuning.frequency) -> tuning.mode
            else -> band.mode
        }
        scanRange(range, tuning.copy(mode = mode, width = if (mode == tuning.mode) tuning.width else savedWidth(mode)))
    }

    private fun scanRange(range: LongRange, tuning: Tuning) = setScanner(true) { rate, center ->
        BandScan.range(range, rate, center, tuning, stopOnSignal)
    }

    private fun scanMemories(name: String, channels: List<Memory>) {
        if (channels.isEmpty()) {
            showMessage("Salve memórias para poder varrê-las.")
            return
        }
        if (engine !is ReceiverEngine) {
            showMessage("Ligue a recepção para usar o scanner.")
            return
        }
        if (source == SourceKind.FILE) {
            showMessage("Um arquivo IQ só tem a faixa que foi gravada. Use o Scanner para listar os sinais dela.")
            return
        }
        val list = channels.map {
            val width = it.width ?: savedWidth(it.mode)
            ScanHit(tuning.copy(frequency = it.frequency, mode = it.mode, width = width), -120f, it.name)
        }
        setScanner(true) { rate, center -> BandScan.channels(name, list, rate, center, stopOnSignal) }
    }

    /** Sem [create], lista os sinais visíveis, como no microfone. */
    private fun setScanner(enabled: Boolean, create: ((rate: Int, center: Long) -> BandScan)? = null) {
        val receiver = engine as? ReceiverEngine
        val interrupted = bandScan
        bandScan = null
        receiver?.muted = false
        // Entre um sinal e outro a captura está longe do VFO.
        if (interrupted != null && interrupted.listening == null) receiver?.moveCenter(captureCenter(tuning.frequency))
        scanning = enabled
        scanButton.text = if (enabled) "Parar scanner" else "Scanner"
        if (enabled && receiver != null && create != null) {
            showMessage(null)
            removeCallbacks(analyzeMode)
            receiver.cancelDetection()
            bandScan = create(receiver.rate, lastFrame?.center ?: captureCenter(tuning.frequency))
                .also { follow(it.begin(SystemClock.uptimeMillis())) }
        }
        scanOptions.visibility = if (receiver == null || source == SourceKind.FILE) GONE else VISIBLE
        scanPanel.visibility = if (enabled || interrupted != null && displayedHits.isNotEmpty()) VISIBLE else GONE
        updateScanOptions()
        if (enabled) {
            refreshScanner(force = true)
            scanPanel.post { scanPanel.requestRectangleOnScreen(Rect(0, 0, scanPanel.width, scanPanel.height)) }
        } else {
            detectedAt = null
            scheduleMode()
            interrupted?.let { scanStatus.text = "Scanner parado  ·  ${countSignals(it.hits.size)}" }
        }
    }

    private fun updateScanOptions() {
        scanStop.text = if (stopOnSignal) "Para nos sinais" else "Só lista os sinais"
        scanStop.contentDescription = "${scanStop.text}. Tocar para mudar"
        highlight(scanStop, stopOnSignal)
        scanNext.text = if (bandScan == null) "Fechar lista" else "Próximo sinal"
        scanIgnore.visibility = if (bandScan == null) GONE else VISIBLE
    }

    private fun toggleStopOnSignal() {
        stopOnSignal = !stopOnSignal
        prefs.edit().putBoolean("scan.stop", stopOnSignal).apply()
        bandScan?.let {
            it.stopOnSignal = stopOnSignal
            if (!stopOnSignal && it.listening != null) follow(it.skip(SystemClock.uptimeMillis()))
        }
        updateScanOptions()
    }

    private fun nextSignal() {
        val scan = bandScan
        if (scan == null) scanPanel.visibility = GONE
        else follow(scan.skip(SystemClock.uptimeMillis()))
    }

    private fun ignoreSignal() {
        val scan = bandScan ?: return
        val action = scan.ignore(SystemClock.uptimeMillis())
        if (action == null) showMessage("Espere o scanner parar num sinal para ignorá-lo.") else follow(action)
    }

    private fun advanceScan(frame: RadioFrame) {
        bandScan?.feed(frame, SystemClock.uptimeMillis())?.let(::follow)
    }

    private fun follow(action: BandScan.Action) {
        val receiver = engine as? ReceiverEngine ?: return
        receiver.muted = action is BandScan.Action.Move
        when (action) {
            is BandScan.Action.Move -> receiver.moveCenter(action.center)
            is BandScan.Action.Listen -> action.hit.tuning.let {
                changeTuning(tuning.copy(frequency = it.frequency, mode = it.mode, width = it.width), byScanner = true)
            }
        }
    }

    private fun scanCaption(scan: BandScan): String {
        val listening = scan.listening
        val state = if (listening != null) "Parado em ${nameOf(listening)}"
            else "Varrendo ${scan.subject}"
        return "$state  ·  ${countSignals(scan.hits.size)}"
    }

    private fun nameOf(hit: ScanHit) = listOfNotNull(hit.name, scale.label(hit.frequency, 4)).joinToString("  ·  ")

    private fun countSignals(count: Int) = when (count) {
        0 -> "nenhum sinal"
        1 -> "1 sinal"
        else -> "$count sinais"
    }

    private fun refreshScanner(force: Boolean = false) {
        if (!scanning) return
        val now = SystemClock.uptimeMillis()
        if (!force && now - scanUpdated < 400) return
        scanUpdated = now
        val scan = bandScan
        val hits = (scan?.hits ?: signals()
            .take(8)
            .map { ScanHit(tuning.copy(frequency = frequencyOf(it)), it.levelDb) }
            .distinctBy { it.frequency }
            .sortedBy { it.frequency }).map { it to it.levelDb.roundToInt() }
        val caption = when {
            scan != null -> scanCaption(scan)
            plot.visibleWindow() == null -> "Aguardando sinal"
            hits.isEmpty() -> "Nenhum sinal nesta janela"
            hits.size == 1 -> "1 sinal nesta janela"
            else -> "${hits.size} sinais nesta janela"
        }
        if (scanStatus.text.toString() != caption) scanStatus.text = caption
        if (displayedHits.map { it.first.frequency } == hits.map { it.first.frequency }) {
            for (index in hits.indices) {
                val (hit, level) = hits[index]
                if (level != displayedHits[index].second) {
                    (scanHits.getChildAt(index) as TextView).text = "${nameOf(hit)}  ·  $level dBFS"
                }
            }
            displayedHits = hits
            return
        }
        displayedHits = hits
        scanHits.removeAllViews()
        for ((hit, level) in hits) {
            scanHits.addView(
                control("${nameOf(hit)}  ·  $level dBFS") {
                    if (hit.name == null && scan == null) moveTo(hit.frequency)
                    else recall(hit.frequency, hit.tuning.mode, hit.tuning.width)
                },
                LinearLayout.LayoutParams(-2, dp(43)).apply { marginEnd = dp(6) }
            )
        }
    }

    private fun signals(): List<SignalHit> = plot.signals(
        if (scale == SpectrumScale.AUDIO) AUDIO_TONE_WIDTH else tuning.width
    )

    private fun frequencyOf(hit: SignalHit): Long =
        if (scale == SpectrumScale.AUDIO) hit.frequency.coerceIn(scale.range)
        else SpectrumScanner.place(hit, tuning)

    private fun autoTune() {
        val window = plot.visibleWindow()
        if (window == null) {
            showMessage("Ligue a recepção para usar este recurso.")
            return
        }
        val hit = if (scale == SpectrumScale.AUDIO) signals().firstOrNull()
            else SpectrumScanner.choose(signals(), tuning.frequency, window, tuning.mode, tuning.width)
        if (hit == null) {
            showMessage("Nenhum sinal adequado nesta janela.")
            return
        }
        val selected = frequencyOf(hit)
        moveTo(selected)
        showMessage(
            (if (scale == SpectrumScale.AUDIO) "Tom mais forte em " else "Sintonia automática em ") +
                "${scale.label(selected, 4)}."
        )
    }

    private fun showMessage(value: String?) {
        message.text = value.orEmpty()
        message.visibility = if (value == null) GONE else VISIBLE
    }

    /** [action] só recebe mudanças feitas com o dedo. */
    private fun slider(description: String, value: Int, action: (Int) -> Unit) = SeekBar(activity).apply {
        max = 100
        progress = value
        contentDescription = description
        progressTintList = ColorStateList.valueOf(ACCENT)
        thumbTintList = ColorStateList.valueOf(ACCENT)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(view: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) action(value)
            }
            override fun onStartTrackingTouch(view: SeekBar) = Unit
            override fun onStopTrackingTouch(view: SeekBar) = Unit
        })
    }

    private fun horizontalScroll(content: LinearLayout.() -> Unit) = HorizontalScrollView(activity).apply {
        isHorizontalScrollBarEnabled = false
        addView(row(content))
    }

    private fun row(content: LinearLayout.() -> Unit) = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        content()
    }

    private fun spaced(top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }

    private fun control(text: String, primary: Boolean = false, action: () -> Unit): TextView =
        label(text, 14f, if (primary) 0xFF062132.toInt() else SPLASH_WHITE, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(42)
            setPadding(dp(12), 0, dp(12), 0)
            background = controlBackground(if (primary) ACCENT else CONTROL)
            setOnClickListener { action() }
        }

    private fun compact(action: () -> Unit): TextView = control("", action = action).apply {
        setPadding(dp(4), 0, dp(4), 0)
        maxLines = 1
        setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, TypedValue.COMPLEX_UNIT_SP)
    }

    private fun highlight(button: TextView, active: Boolean) {
        button.background = controlBackground(if (active) ACCENT else CONTROL)
        button.setTextColor(if (active) 0xFF062132.toInt() else SPLASH_WHITE)
        button.isSelected = active
    }

    private fun label(text: String, size: Float, color: Int, bold: Boolean = false) = TextView(activity).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        includeFontPadding = false
    }

    private fun controlBackground(color: Int) = RippleDrawable(ColorStateList.valueOf(RIPPLE), rounded(color, 9), null)

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun dp(value: Int) = activity.dp(value)
    private fun getString(id: Int) = activity.getString(id)

    private companion object {
        const val PRIVACY_URL = "https://github.com/alexpmr/sdr-android/blob/main/docs/privacidade.md"
        const val ACCENT = 0xFF63DEEF.toInt()
        const val PANEL = 0xFF101F3C.toInt()
        const val CONTROL = 0xFF172E4B.toInt()
        const val RIPPLE = 0x4063DEEF
        const val AUDIO_STEP = 10L
        const val TIMELINE = 10_000
        const val MAX_CSV = 2_000_000
        const val AUDIO_TONE_WIDTH = 60
    }
}

/** Gravação IQ escolhida pelo usuário. */
private data class IqFile(val uri: Uri, val name: String, val center: Long) {
    /** As gravações do app deixam a estação ao lado do centro. */
    val offset get() = if (name.startsWith("PT2VHF-IQ")) 15_000 else 0
}

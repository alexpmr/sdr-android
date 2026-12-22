package io.github.alexpmr.sdrandroid

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.SystemClock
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
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

internal class ReceiverScreen(private val activity: MainActivity) : FrameLayout(activity) {
    private val prefs = activity.getSharedPreferences("receiver", Context.MODE_PRIVATE)
    private var tuning = Tuning(
        frequency = prefs.getLong("frequency", DEMO_PRESETS.first().frequency)
            .coerceIn(MIN_FREQUENCY, MAX_FREQUENCY),
        mode = RadioMode.entries.firstOrNull { it.name == prefs.getString("mode", null) } ?: RadioMode.NFM,
        volume = prefs.getFloat("volume", 0.55f).coerceIn(0f, 1f),
        squelch = prefs.getFloat("squelch", -999f).takeIf { it in -90f..-20f }
    )
    private var endpoint: Endpoint? = null
    private var usb = prefs.getBoolean("usb", false)
    private var engine: ReceiverEngine? = null
    private var session = 0
    private var scanning = false
    private var scanUpdated = 0L
    private var displayedHits = emptyList<Pair<Long, Int>>()
    private val audioManager = activity.getSystemService(AudioManager::class.java)
    private val audioFocus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
        .setOnAudioFocusChangeListener { focus ->
            if (focus < 0 && engine != null) stop("Áudio interrompido pelo Android.")
        }
        .build()

    private val plot = SpectrumView(activity, ::updateZoom) { changeTuning(tuning.copy(frequency = it)) }
    private val title = label(getString(R.string.app_name), 19f, SPLASH_WHITE, true)
    private val status = label("DESLIGADO", 11f, SPLASH_MUTED, true)
    private val sourceButton = control("Simulador  ▾") { showSourcePicker() }
    private val powerButton = control("Ligar", primary = true) {
        if (engine == null) start() else stop()
    }
    private val message = label("", 13f, SPLASH_MUTED).apply { visibility = GONE }
    val sstv = SstvPanel(activity, { engine != null }, { stop() })
    private val frequency = label("", 34f, SPLASH_WHITE, true).apply {
        gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        maxLines = 1
        setAutoSizeTextTypeUniformWithConfiguration(17, 34, 1, TypedValue.COMPLEX_UNIT_SP)
        background = RippleDrawable(ColorStateList.valueOf(RIPPLE), null, rounded(PANEL, 12))
        setOnClickListener { showFrequencyInput() }
    }
    private val signal = label("Nível RF  ·  — dBFS", 12f, SPLASH_MUTED)
    private val squelch = control("Squelch") { showSquelchPicker() }
    private val zoomButton = control("Zoom 1×") { plot.resetZoom() }.apply {
        contentDescription = "Restaurar zoom do espectro"
    }
    private val scanButton = control("Scanner") { toggleScanner() }
    private val autoButton = control("Auto sintonia") { autoTune() }
    private val scanStatus = label("", 13f, SPLASH_MUTED)
    private val scanHits = row { }
    private val scanPanel = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        visibility = GONE
        addView(scanStatus)
        addView(HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            addView(scanHits)
        }, spaced(5))
    }
    private val modeButtons = RadioMode.entries.associateWith { mode ->
        control(mode.label) { changeTuning(tuning.copy(mode = mode)) }
    }
    private val presets = horizontalScroll {
        for (preset in DEMO_PRESETS) {
            addView(control(preset.name) {
                changeTuning(tuning.copy(frequency = preset.frequency, mode = preset.mode))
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
        })
        content.addView(row {
            addView(sourceButton, LinearLayout.LayoutParams(0, dp(46), 1f))
            addView(powerButton, LinearLayout.LayoutParams(dp(108), dp(46)).apply { marginStart = dp(8) })
        }, spaced(13))
        content.addView(message, spaced(8))
        content.addView(control("SSTV RX") {
            if (sstv.visibility == VISIBLE) {
                sstv.stop()
                sstv.visibility = GONE
            } else {
                sstv.visibility = VISIBLE
            }
        }, spaced(8))
        content.addView(sstv, spaced(7))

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
            addView(horizontalScroll {
                for (button in modeButtons.values) {
                    addView(button, LinearLayout.LayoutParams(-2, dp(41)).apply { marginEnd = dp(5) })
                }
            }, spaced(3))
        }
        content.addView(tuner, spaced(13))

        val plotHeight = (resources.configuration.screenHeightDp * 0.36).roundToInt().coerceIn(218, 350)
        content.addView(plot, LinearLayout.LayoutParams(-1, dp(plotHeight)).apply { topMargin = dp(12) })
        content.addView(row {
            for (control in listOf(zoomButton, scanButton, autoButton)) {
                addView(control, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(5) })
            }
        }, spaced(8))
        content.addView(scanPanel, spaced(7))

        content.addView(row {
            addView(signal, LinearLayout.LayoutParams(0, -2, 1f))
            addView(squelch, LinearLayout.LayoutParams(-2, dp(42)))
        }, spaced(7))

        content.addView(row {
            val volumeLabel = label("Volume", 13f, SPLASH_MUTED)
            addView(volumeLabel)
            addView(SeekBar(activity).apply {
                max = 100
                progress = (tuning.volume * 100).roundToInt()
                contentDescription = "Volume do receptor"
                progressTintList = ColorStateList.valueOf(ACCENT)
                thumbTintList = ColorStateList.valueOf(ACCENT)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(view: SeekBar, value: Int, fromUser: Boolean) {
                        if (fromUser) changeTuning(tuning.copy(volume = value / 100f))
                    }
                    override fun onStartTrackingTouch(view: SeekBar) = Unit
                    override fun onStopTrackingTouch(view: SeekBar) = Unit
                })
            }, LinearLayout.LayoutParams(0, dp(38), 1f))
        })
        content.addView(presetsTitle, spaced(11))
        content.addView(presets, spaced(5))
        content.addView(control("Política de privacidade") {
            if (!activity.openLink(PRIVACY_URL)) showMessage("Leia a política em $PRIVACY_URL")
        }, spaced(18))
        updateSource()
        updateTuner()
    }

    fun stop(reason: String? = null) {
        val running = engine ?: return
        session++
        engine = null
        running.close()
        sstv.radioStopped()
        audioManager.abandonAudioFocusRequest(audioFocus)
        plot.clear()
        if (scanning) setScanner(false)
        signal.text = "Nível RF  ·  — dBFS"
        status.text = "DESLIGADO"
        status.setTextColor(SPLASH_MUTED)
        powerButton.text = "Ligar"
        showMessage(reason)
    }

    private fun start() {
        if (usb) {
            status.text = "ABRINDO USB"
            status.setTextColor(ACCENT)
            showMessage(null)
            activity.requestUsb(captureCenter(tuning.frequency))
        } else {
            receive(endpoint?.let(::RtlTcpSource) ?: SimulatorSource())
        }
    }

    fun usbOpened(opened: UsbSession) {
        stop()
        if (receive(UsbDriverSource(opened))) showMessage(opened.device?.let { "Dongle: $it" })
    }

    fun usbFailed(reason: String?) {
        status.text = "DESLIGADO"
        status.setTextColor(SPLASH_MUTED)
        showMessage(reason)
    }

    private fun receive(source: IqSource): Boolean {
        if (audioManager.requestAudioFocus(audioFocus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            source.close()
            status.text = "DESLIGADO"
            status.setTextColor(SPLASH_MUTED)
            showMessage("O Android não liberou a saída de áudio.")
            return false
        }
        val token = ++session
        val pendingFrame = AtomicReference<RadioFrame?>()
        val receiver = ReceiverEngine(
            source, tuning,
            onConnected = {
                activity.runOnUiThread {
                    if (session == token) {
                        status.text = "RECEBENDO"
                        status.setTextColor(ACCENT)
                    }
                }
            },
            onFrame = { frame ->
                if (pendingFrame.getAndSet(frame) == null) {
                    activity.runOnUiThread {
                        val latest = pendingFrame.getAndSet(null)
                        if (session == token && latest != null) {
                            plot.render(latest)
                            refreshScanner()
                            val squelchLabel = if (latest.squelchOpen) "" else "  ·  silenciado"
                            val level = "Nível RF  ·  ${latest.levelDb.roundToInt()} dBFS$squelchLabel"
                            if (signal.text.toString() != level) signal.text = level
                        }
                    }
                }
            },
            onError = { error -> activity.runOnUiThread { if (session == token) stop(error) } },
            onAudio = sstv::acceptRadio
        )
        engine = receiver
        status.text = "CONECTANDO"
        status.setTextColor(ACCENT)
        powerButton.text = "Desligar"
        showMessage(null)
        receiver.start()
        return true
    }

    private fun showSourcePicker() {
        AlertDialog.Builder(activity).setTitle("Fonte IQ")
            .setItems(arrayOf("Simulador", "RTL-SDR por USB (OTG)", "Servidor rtl_tcp")) { _, selected ->
                when (selected) {
                    0 -> selectSource(null)
                    1 -> selectSource(null, usbDongle = true)
                    else -> showEndpointInput()
                }
            }.show()
    }

    private fun selectSource(value: Endpoint?, usbDongle: Boolean = false) {
        stop()
        endpoint = value
        usb = usbDongle
        prefs.edit().putBoolean("usb", usb).apply()
        updateSource()
        showMessage(when {
            usb -> "Conecte o dongle com um cabo OTG e toque em Ligar."
            else -> value?.let { "${it.host}  ·  porta ${it.port}" }
        })
    }

    private fun updateSource() {
        val simulator = !usb && endpoint == null
        sourceButton.text = when {
            usb -> "RTL-SDR USB  ▾"
            simulator -> "Simulador  ▾"
            else -> "rtl_tcp  ▾"
        }
        presetsTitle.visibility = if (simulator) VISIBLE else GONE
        presets.visibility = presetsTitle.visibility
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
                    selectSource(Endpoint(address, number))
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    private fun showFrequencyInput() {
        val input = EditText(activity).apply {
            keyListener = DigitsKeyListener.getInstance("0123456789.,")
            setRawInputType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
            setText(mhz(tuning.frequency))
            setSelectAllOnFocus(true)
            isSingleLine = true
            hint = "Ex. 145,430"
        }
        val field = FrameLayout(activity).apply {
            setPadding(dp(24), 0, dp(24), 0)
            addView(input, LayoutParams(-1, -2))
        }
        val dialog = AlertDialog.Builder(activity).setTitle("Frequência em MHz").setView(field)
            .setNegativeButton("Cancelar", null).setPositiveButton("Sintonizar", null).create()
        dialog.setOnShowListener {
            input.requestFocus()
            dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val parsed = parseFrequencyMhz(input.text.toString())
                if (parsed == null) {
                    input.error = "Informe uma frequência entre 0,1 e 2.000 MHz."
                } else {
                    changeTuning(tuning.copy(frequency = parsed))
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    private fun showSquelchPicker() {
        val thresholds = listOf(null, -75f, -60f, -45f, -30f)
        AlertDialog.Builder(activity).setTitle("Squelch")
            .setSingleChoiceItems(
                thresholds.map { if (it == null) "Aberto" else "${it.toInt()} dBFS" }.toTypedArray(),
                thresholds.indexOf(tuning.squelch)
            ) { dialog, which ->
                changeTuning(tuning.copy(squelch = thresholds[which]))
                dialog.dismiss()
            }.setNegativeButton("Cancelar", null).show()
    }

    private fun step(direction: Int) {
        val next = (tuning.frequency + direction * tuning.mode.step).coerceIn(MIN_FREQUENCY, MAX_FREQUENCY)
        changeTuning(tuning.copy(frequency = next))
    }

    private fun changeTuning(value: Tuning) {
        if (value == tuning) return
        tuning = value
        engine?.tuning = value
        prefs.edit().putLong("frequency", value.frequency).putString("mode", value.mode.name)
            .putFloat("volume", value.volume).putFloat("squelch", value.squelch ?: -999f).apply()
        updateTuner()
    }

    private fun updateTuner() {
        val display = "${mhz(tuning.frequency)} MHz"
        frequency.text = display
        frequency.contentDescription = "Ajustar frequência. $display"
        squelch.text = tuning.squelch?.let { "SQL  ${it.toInt()}" } ?: "SQL  aberto"
        for ((mode, button) in modeButtons) {
            val active = mode == tuning.mode
            button.background = controlBackground(if (active) ACCENT else CONTROL)
            button.setTextColor(if (active) 0xFF062132.toInt() else SPLASH_WHITE)
            button.isSelected = active
        }
        val autoAvailable = tuning.mode != RadioMode.USB && tuning.mode != RadioMode.LSB
        autoButton.isEnabled = autoAvailable
        autoButton.alpha = if (autoAvailable) 1f else 0.5f
        plot.setTuning(tuning)
        refreshScanner(force = true)
    }

    private fun updateZoom(zoom: Double) {
        val text = if (zoom < 1.05) "Zoom 1×"
        else "Zoom ${String.format(Locale.forLanguageTag("pt-BR"), "%.1f", zoom)}×"
        if (zoomButton.text.toString() != text) zoomButton.text = text
        refreshScanner()
    }

    private fun toggleScanner() {
        if (!scanning && engine == null) {
            showMessage("Ligue a recepção para usar o scanner.")
            return
        }
        setScanner(!scanning)
    }

    private fun setScanner(enabled: Boolean) {
        scanning = enabled
        scanButton.text = if (enabled) "Parar scanner" else "Scanner"
        scanPanel.visibility = if (enabled) VISIBLE else GONE
        if (enabled) refreshScanner(force = true)
    }

    private fun refreshScanner(force: Boolean = false) {
        if (!scanning) return
        val now = SystemClock.uptimeMillis()
        if (!force && now - scanUpdated < 400) return
        scanUpdated = now
        val hits = plot.signals(tuning.mode)
            .take(8)
            .map { SpectrumScanner.tune(it, tuning.mode) to it.levelDb.roundToInt() }
            .distinctBy { it.first }
            .sortedBy { it.first }
        val caption = when {
            plot.visibleWindow() == null -> "Aguardando IQ"
            hits.isEmpty() -> "Nenhum sinal nesta janela"
            hits.size == 1 -> "1 sinal nesta janela"
            else -> "${hits.size} sinais nesta janela"
        }
        if (scanStatus.text.toString() != caption) scanStatus.text = caption
        if (displayedHits.map { it.first } == hits.map { it.first }) {
            for (index in hits.indices) {
                if (hits[index] != displayedHits[index]) {
                    val (frequency, level) = hits[index]
                    (scanHits.getChildAt(index) as TextView).text = "${mhz(frequency, 4)} MHz  ·  $level dBFS"
                }
            }
            displayedHits = hits
            return
        }
        displayedHits = hits
        scanHits.removeAllViews()
        for ((frequency, level) in hits) {
            scanHits.addView(
                control("${mhz(frequency, 4)} MHz  ·  $level dBFS") {
                    changeTuning(tuning.copy(frequency = frequency))
                },
                LinearLayout.LayoutParams(-2, dp(43)).apply { marginEnd = dp(6) }
            )
        }
    }

    private fun autoTune() {
        val window = plot.visibleWindow()
        if (window == null) {
            showMessage("Ligue a recepção para usar a sintonia automática.")
            return
        }
        val hit = SpectrumScanner.choose(plot.signals(tuning.mode), tuning.frequency, window, tuning.mode)
        if (hit == null) {
            showMessage("Nenhum sinal adequado nesta janela.")
            return
        }
        val selected = SpectrumScanner.tune(hit, tuning.mode)
        changeTuning(tuning.copy(frequency = selected))
        showMessage("Sintonia automática em ${mhz(selected, 4)} MHz.")
    }

    private fun showMessage(value: String?) {
        message.text = value.orEmpty()
        message.visibility = if (value == null) GONE else VISIBLE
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
    }
}

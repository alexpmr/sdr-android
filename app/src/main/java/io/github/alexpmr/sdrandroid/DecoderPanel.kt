package io.github.alexpmr.sdrandroid

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** APRS, DTMF e CTCSS no áudio recebido. Só trabalha enquanto está aberto. */
internal class DecoderPanel(
    private val activity: MainActivity,
    button: (String, () -> Unit) -> TextView,
    tuneAprs: () -> Unit
) : LinearLayout(activity) {
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.ROOT)
    private val packets = ArrayDeque<String>()
    private var digits = ""
    private val hint = text(13f, SPLASH_MUTED)
    private val ctcss = text(14f)
    private val dtmf = text(14f)
    private val aprs = text(13f).apply { setTextIsSelectable(true) }
    val tuneButton = button("APRS 145,570") { tuneAprs() }
    @Volatile private var open = false
    private var session: Session? = null

    init {
        orientation = VERTICAL
        visibility = GONE
        background = GradientDrawable().apply {
            setColor(0xFF101F3C.toInt())
            cornerRadius = activity.dp(14).toFloat()
        }
        setPadding(activity.dp(12), activity.dp(10), activity.dp(12), activity.dp(10))
        addView(text(16f).apply {
            text = "Decodificadores"
            setTypeface(typeface, Typeface.BOLD)
        })
        for (view in listOf(hint, ctcss, dtmf, aprs)) addView(view, spaced(5))
        addView(LinearLayout(activity).apply {
            addView(tuneButton, LayoutParams(0, activity.dp(42), 1.4f))
            addView(button("Limpar") { clear() }, LayoutParams(0, activity.dp(42), 1f).apply { marginStart = activity.dp(6) })
        }, spaced(8))
        clear()
        showTone(null)
    }

    fun toggle(): Boolean {
        open = !open
        visibility = if (open) VISIBLE else GONE
        return open
    }

    fun setHint(value: String) {
        if (hint.text.toString() != value) hint.text = value
    }

    /** Chamado na thread do sinal, antes do squelch e do tratamento do áudio. */
    fun accept(samples: FloatArray, count: Int, frequency: Long, rate: Int) {
        if (!open) {
            session = null
            return
        }
        val current = session?.takeIf { it.frequency == frequency && it.rate == rate }
            ?: Session(frequency, rate).also {
                session = it
                post { showTone(null) }
            }
        current.accept(samples, count)
    }

    private fun received(frame: Ax25Frame) {
        val via = if (frame.path.isEmpty()) "" else "  via ${frame.path.joinToString(", ")}"
        packets.addFirst("${clock.format(Date())}  ${frame.source}$via\n${AprsReport.of(frame).describe()}")
        while (packets.size > 15) packets.removeLast()
        aprs.text = packets.joinToString("\n\n")
    }

    private fun clear() {
        packets.clear()
        digits = ""
        aprs.text = "APRS  ·  nenhum pacote"
        dtmf.text = "DTMF  ·  nenhum dígito"
    }

    private fun showTone(tone: Double?) {
        ctcss.text = "CTCSS  ·  " +
            (tone?.let { String.format(Locale.forLanguageTag("pt-BR"), "%.1f Hz", it) } ?: "nenhum subtom")
    }

    private fun spaced(top: Int) = LayoutParams(-1, -2).apply { topMargin = activity.dp(top) }

    private fun text(size: Float, color: Int = SPLASH_WHITE) = TextView(activity).apply {
        textSize = size
        setTextColor(color)
    }

    private inner class Session(val frequency: Long, val rate: Int) {
        private val aprs = AprsDecoder(rate) { frame -> post { received(frame) } }
        private val dtmf = DtmfDecoder(rate) { digit ->
            post {
                digits = (digits + digit).takeLast(40)
                this@DecoderPanel.dtmf.text = "DTMF  ·  $digits"
            }
        }
        private val ctcss = CtcssDetector(rate) { tone -> post { showTone(tone) } }

        fun accept(samples: FloatArray, count: Int) {
            aprs.accept(samples, count)
            dtmf.accept(samples, count)
            ctcss.accept(samples, count)
        }
    }
}

package io.github.alexpmr.sdrandroid

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToLong

internal class SpectrumView(
    context: Context,
    private val onNavigate: (Double) -> Unit,
    private val onRecenter: (Long) -> Unit,
    private val onLevels: (WaterfallLevels) -> Unit,
    private val onTune: (Long) -> Unit
) : View(context) {
    private val waterfall = Bitmap.createBitmap(COLUMNS, ROWS, Bitmap.Config.ARGB_8888)
    private val pixels = IntArray(COLUMNS * ROWS)
    private val history = WaterfallHistory(ROWS)
    private var framesUntilAuto = 0
    private var colors = IntArray(256)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val graph = RectF()
    private val destination = RectF()
    private val viewport = SpectrumViewport()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var previousX = 0f
    private var previousSpan = 1f
    private var gesture = Gesture.SCROLLING
    private var requestedAt = 0L
    private var requestedCenter = 0L
    private var follow = true
    private var frame: RadioFrame? = null
    private var marker = 0L
    private var channel = 0..0
    private var snap: (Double) -> Long = { it.roundToLong() }
    private var tapX: Float? = null

    var palette = WaterfallPalette.PT2VHF
        set(value) {
            field = value
            recolor()
        }
    /** Faixa de cores. Com [autoLevels], acompanha o ruído e os sinais recebidos. */
    var levels = WaterfallLevels(-92f, -9f)
        set(value) {
            field = value
            recolor()
        }
    var autoLevels = true
        set(value) {
            field = value
            framesUntilAuto = 0
        }

    init {
        recolor()
        contentDescription = "Espectro e waterfall. Toque para sintonizar, use a pinça para aproximar e arraste para os lados."
        isClickable = true
    }

    private fun recolor() {
        colors = WaterfallHistory.colors(palette, levels)
        invalidate()
    }

    /** Posição do marcador, largura do canal em torno dele e passo do toque. */
    fun setMarker(frequency: Long, channel: IntRange, snap: (Double) -> Long) {
        if (frequency != marker) {
            follow = true
            if (frame != null) viewport.show(frequency)
        }
        marker = frequency
        this.channel = channel
        this.snap = snap
        invalidate()
    }

    fun clear() {
        frame = null
        history.clear()
        framesUntilAuto = 0
        gesture = Gesture.SCROLLING
        requestedAt = 0
        follow = true
        describeWindow()
        invalidate()
    }

    fun resetZoom() {
        viewport.reset()
        follow = true
        navigated()
    }

    fun visibleWindow(): SpectrumWindow? = frame?.let { viewport.window }

    fun signals(bandwidth: Int): List<SignalHit> = frame?.let {
        val snr = if (it.scale == SpectrumScale.RF) SpectrumScanner.RADIO_SNR else SpectrumScanner.SINGLE_SNR
        SpectrumScanner.find(it, viewport.window, bandwidth, snr)
    }.orEmpty()

    private fun navigated() {
        describeWindow()
        onNavigate(viewport.zoom)
        invalidate()
    }

    private fun describeWindow() {
        val range = frame?.let {
            val window = viewport.window
            " Faixa visível de ${it.scale.number(window.low.roundToLong(), 3)} a ${it.scale.label(window.high.roundToLong(), 3)}."
        }.orEmpty()
        contentDescription = "Espectro e waterfall. Toque para sintonizar, use a pinça para aproximar e arraste para os lados.$range"
    }

    fun render(value: RadioFrame) {
        val previous = frame
        if (previous?.scale != value.scale) history.clear()
        val changedCapture = previous?.center != value.center || previous.rate != value.rate
        val waiting = value.center != requestedCenter && SystemClock.uptimeMillis() - requestedAt < SETTLE_MS
        frame = value
        viewport.setCapture(value.center, value.rate, hold = gesture == Gesture.NAVIGATING || waiting)
        if (changedCapture) {
            if (follow) viewport.show(marker)
            describeWindow()
        }
        history.add(value.spectrum, value.center, value.rate)
        if (autoLevels && --framesUntilAuto <= 0) {
            val target = WaterfallLevels.automatic(value.spectrum)
            levels = if (framesUntilAuto < 0) target else levels.toward(target, AUTO_WEIGHT)
            framesUntilAuto = AUTO_FRAMES
            onLevels(levels)
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val top = context.dp(12).toFloat()
        val axisHeight = context.dp(22).toFloat()
        val split = height * 0.44f
        graph.set(context.dp(10).toFloat(), top, width - context.dp(10).toFloat(), split)
        val waterfallTop = split + axisHeight
        val waterfallBottom = height - context.dp(10)
        if (graph.width() <= 0f || waterfallBottom <= waterfallTop || split <= top) return

        paint.color = Color.rgb(5, 15, 35)
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), context.dp(14).toFloat(), context.dp(14).toFloat(), paint)
        paint.strokeWidth = 1f
        paint.color = Color.rgb(29, 54, 83)
        for (index in 0..4) {
            val x = graph.left + graph.width() * index / 4
            val y = graph.top + graph.height() * index / 4
            canvas.drawLine(x, graph.top, x, graph.bottom, paint)
            canvas.drawLine(graph.left, y, graph.right, y, paint)
        }

        val current = frame
        paint.color = palette.color(0f)
        canvas.drawRect(graph.left, waterfallTop, graph.right, waterfallBottom.toFloat(), paint)
        if (current == null) {
            paint.color = SPLASH_MUTED
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = context.dp(13).toFloat()
            canvas.drawText("Aguardando sinal", graph.centerX(), graph.centerY(), paint)
            return
        }

        val window = viewport.window
        history.paint(window, colors, palette.color(0f), pixels, COLUMNS)
        waterfall.setPixels(pixels, 0, COLUMNS, 0, 0, COLUMNS, ROWS)
        destination.set(graph.left, waterfallTop, graph.right, waterfallBottom.toFloat())
        canvas.drawBitmap(waterfall, null, destination, paint)
        val channelLeft = xFor(window, marker + channel.first)
        val channelRight = xFor(window, marker + channel.last)
        paint.color = 0x264ACEEF
        canvas.drawRect(
            channelLeft.coerceIn(graph.left, graph.right), graph.top,
            channelRight.coerceIn(graph.left, graph.right), graph.bottom, paint
        )

        path.reset()
        val size = current.spectrum.size
        val captureStart = current.center - current.rate / 2.0
        val first = ((window.low - captureStart) / current.rate * size).toInt().coerceIn(0, size - 1)
        val last = ceil((window.high - captureStart) / current.rate * size).toInt().coerceIn(first, size - 1)
        for (index in first..last) {
            val hz = captureStart + index.toDouble() * current.rate / size
            val x = graph.left + graph.width() * ((hz - window.low) / window.width).toFloat()
            val normalized = ((current.spectrum[index] - levels.floorDb) / (levels.spanDb + 5)).coerceIn(0f, 1f)
            val y = graph.bottom - graph.height() * normalized
            if (index == first) path.moveTo(x, y) else path.lineTo(x, y)
        }
        paint.color = 0xFF52E1F8.toInt()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = context.dp(1).toFloat()
        canvas.save()
        canvas.clipRect(graph)
        canvas.drawPath(path, paint)
        canvas.restore()
        paint.style = Paint.Style.FILL

        val position = xFor(window, marker)
        if (position in graph.left..graph.right) {
            paint.color = 0xFFFFA750.toInt()
            canvas.drawLine(position, graph.top, position, graph.bottom, paint)
            canvas.drawLine(position, waterfallTop, position, waterfallBottom.toFloat(), paint)
        }

        paint.typeface = Typeface.MONOSPACE
        paint.textSize = context.dp(10).toFloat()
        paint.color = SPLASH_MUTED
        paint.textAlign = Paint.Align.LEFT
        val baseline = split + axisHeight * 0.65f
        canvas.drawText(current.scale.number(window.low.roundToLong(), 3), graph.left, baseline, paint)
        paint.textAlign = Paint.Align.CENTER
        canvas.drawText(current.scale.label(window.center.roundToLong(), 3), graph.centerX(), baseline, paint)
        paint.textAlign = Paint.Align.RIGHT
        canvas.drawText(current.scale.number(window.high.roundToLong(), 3), graph.right, baseline, paint)
    }

    private fun xFor(window: SpectrumWindow, frequency: Long): Float =
        graph.left + graph.width() * ((frequency - window.low) / window.width).toFloat()

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (frame == null) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                previousX = event.x
                gesture = Gesture.UNDECIDED
                // A rolagem da tela só recebe o toque depois de ele se mostrar vertical.
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                gesture = Gesture.NAVIGATING
                trackPointers(event, -1)
            }
            MotionEvent.ACTION_POINTER_UP -> trackPointers(event, event.actionIndex)
            MotionEvent.ACTION_MOVE -> if (graph.width() > 0) {
                if (event.pointerCount > 1) pinch(event) else drag(event)
            }
            MotionEvent.ACTION_UP -> {
                val tapped = gesture == Gesture.UNDECIDED
                endGesture()
                if (tapped) {
                    tapX = event.x
                    performClick()
                }
            }
            MotionEvent.ACTION_CANCEL -> endGesture()
        }
        return true
    }

    private fun drag(event: MotionEvent) {
        if (gesture == Gesture.UNDECIDED) {
            val dx = abs(event.x - downX)
            val dy = abs(event.y - downY)
            if (dx > slop && dx > dy * 0.6f) {
                gesture = Gesture.NAVIGATING
                previousX = event.x
            } else if (dy > slop * 2 && dy > dx * 1.7f) {
                gesture = Gesture.SCROLLING
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        if (gesture != Gesture.NAVIGATING) return
        slide(event.x - previousX)
        previousX = event.x
        navigated()
    }

    private fun pinch(event: MotionEvent) {
        val middle = (event.getX(0) + event.getX(1)) / 2
        val span = span(event, 0, 1)
        slide(middle - previousX)
        viewport.pinch((span / previousSpan).toDouble(), ((middle - graph.left) / graph.width()).toDouble(), canMove())
        previousX = middle
        previousSpan = span
        navigated()
    }

    /** Retoma a referência quando um dedo entra ou sai, para a janela não saltar. */
    private fun trackPointers(event: MotionEvent, lifted: Int) {
        val fingers = (0 until event.pointerCount).filter { it != lifted }.take(2)
        previousX = fingers.map(event::getX).average().toFloat()
        if (fingers.size == 2) previousSpan = span(event, fingers[0], fingers[1])
    }

    private fun span(event: MotionEvent, first: Int, second: Int): Float =
        maxOf(hypot(event.getX(first) - event.getX(second), event.getY(first) - event.getY(second)), context.dp(16).toFloat())

    private fun canMove() = frame?.scale == SpectrumScale.RF

    private fun slide(distance: Float) {
        follow = false
        val fraction = (distance / graph.width()).toDouble()
        if (!canMove()) {
            viewport.drag(fraction)
            return
        }
        viewport.pan(fraction)
        val now = SystemClock.uptimeMillis()
        if (viewport.overflow != 0.0 && now - requestedAt > RECENTER_MS) requestCapture(now)
    }

    /** Pede o IQ da região para onde o gráfico foi arrastado. */
    private fun requestCapture(now: Long) {
        requestedAt = now
        requestedCenter = viewport.wantedCenter
        onRecenter(requestedCenter)
    }

    private fun endGesture() {
        parent?.requestDisallowInterceptTouchEvent(false)
        if (gesture == Gesture.NAVIGATING && viewport.overflow != 0.0) requestCapture(SystemClock.uptimeMillis())
        gesture = Gesture.SCROLLING
    }

    override fun performClick(): Boolean {
        super.performClick()
        val scale = frame?.scale ?: return false
        val x = tapX ?: return false
        tapX = null
        if (graph.width() <= 0f || x !in graph.left..graph.right) return false
        val raw = viewport.window.frequencyAt(((x - graph.left) / graph.width()).toDouble())
        onTune(snap(raw).coerceIn(scale.range))
        return true
    }

    private enum class Gesture { UNDECIDED, NAVIGATING, SCROLLING }

    private companion object {
        const val COLUMNS = 512
        const val ROWS = 112
        const val RECENTER_MS = 400L
        const val SETTLE_MS = 2_500L
        /** Quadros até reavaliar o ajuste automático e peso de cada reavaliação. */
        const val AUTO_FRAMES = 6
        const val AUTO_WEIGHT = 0.35f
    }
}

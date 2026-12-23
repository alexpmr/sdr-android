package io.github.alexpmr.sdrandroid

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal class SpectrumView(
    context: Context,
    private val onNavigate: (Double) -> Unit,
    private val onTune: (Long) -> Unit
) : View(context) {
    private val waterfall = Bitmap.createBitmap(512, 112, Bitmap.Config.ARGB_8888)
    private val row = IntArray(waterfall.width)
    private val palette = IntArray(256, ::waterfallColor)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val graph = RectF()
    private val source = Rect()
    private val destination = RectF()
    private val viewport = SpectrumViewport()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var previousX = 0f
    private var dragged = false
    private var multiplePointers = false
    private val scaling = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            if (graph.width() <= 0 || frame == null) return false
            val anchor = ((detector.focusX - graph.left) / graph.width()).toDouble()
            viewport.pinch(detector.scaleFactor.toDouble(), anchor)
            navigated()
            return true
        }
    }).apply { isQuickScaleEnabled = false }
    private var nextRow = waterfall.height - 1
    private var firstRow = 0
    private var frame: RadioFrame? = null
    private var marker = 0L
    private var channel = 0..0
    private var snap: (Double) -> Long = { it.roundToLong() }
    private var tapX: Float? = null

    init {
        waterfall.eraseColor(WATERFALL_EMPTY)
        contentDescription = "Espectro e waterfall. Toque para sintonizar, use a pinça para aproximar e arraste para os lados."
        isClickable = true
    }

    /** Posição do marcador, largura do canal em torno dele e passo do toque. */
    fun setMarker(frequency: Long, channel: IntRange, snap: (Double) -> Long) {
        marker = frequency
        this.channel = channel
        this.snap = snap
        invalidate()
    }

    fun clear() {
        frame = null
        clearHistory()
        describeWindow()
        invalidate()
    }

    fun resetZoom() {
        viewport.reset()
        navigated()
    }

    fun visibleWindow(): SpectrumWindow? = frame?.let { viewport.window }

    fun signals(bandwidth: Int): List<SignalHit> =
        frame?.let { SpectrumScanner.find(it, viewport.window, bandwidth) }.orEmpty()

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

    private fun clearHistory() {
        firstRow = 0
        nextRow = waterfall.height - 1
        waterfall.eraseColor(WATERFALL_EMPTY)
    }

    fun render(value: RadioFrame) {
        val changedCapture = frame?.center != value.center || frame?.rate != value.rate
        if (changedCapture) {
            clearHistory()
            viewport.setCapture(value.center, value.rate)
        }
        frame = value
        if (changedCapture) describeWindow()
        val window = value.spectrum.size / row.size
        for (index in row.indices) {
            val start = index * window
            var maximum = -120f
            for (bin in start until start + window) maximum = maxOf(maximum, value.spectrum[bin])
            val intensity = ((maximum - value.scale.floorDb - 7f) / (value.scale.spanDb - 9f) * 255).roundToInt().coerceIn(0, 255)
            row[index] = palette[intensity]
        }
        waterfall.setPixels(row, 0, row.size, 0, nextRow, row.size, 1)
        firstRow = nextRow
        nextRow = if (nextRow == 0) waterfall.height - 1 else nextRow - 1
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
        paint.color = WATERFALL_EMPTY
        canvas.drawRect(graph.left, waterfallTop, graph.right, waterfallBottom.toFloat(), paint)
        if (current == null) {
            paint.color = SPLASH_MUTED
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = context.dp(13).toFloat()
            canvas.drawText("Aguardando sinal", graph.centerX(), graph.centerY(), paint)
            return
        }

        drawWaterfall(canvas, waterfallTop, waterfallBottom.toFloat())
        val window = viewport.window
        val channelLeft = xFor(window, marker + channel.first)
        val channelRight = xFor(window, marker + channel.last)
        paint.color = 0x264ACEEF
        canvas.drawRect(
            channelLeft.coerceIn(graph.left, graph.right), graph.top,
            channelRight.coerceIn(graph.left, graph.right), graph.bottom, paint
        )

        path.reset()
        val size = current.spectrum.size
        val first = (viewport.leftFraction * size).toInt().coerceIn(0, size - 1)
        val last = ceil(viewport.rightFraction * size).toInt().coerceIn(first, size - 1)
        val captureStart = current.center - current.rate / 2.0
        for (index in first..last) {
            val hz = captureStart + index.toDouble() * current.rate / size
            val x = graph.left + graph.width() * ((hz - window.low) / window.width).toFloat()
            val normalized = ((current.spectrum[index] - current.scale.floorDb) / current.scale.spanDb).coerceIn(0f, 1f)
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

    private fun drawWaterfall(canvas: Canvas, top: Float, bottom: Float) {
        val segment = top + (bottom - top) * (waterfall.height - firstRow) / waterfall.height
        val left = (viewport.leftFraction * waterfall.width).toInt().coerceIn(0, waterfall.width - 1)
        val right = ceil(viewport.rightFraction * waterfall.width).toInt().coerceIn(left + 1, waterfall.width)
        source.set(left, firstRow, right, waterfall.height)
        destination.set(graph.left, top, graph.right, segment)
        canvas.drawBitmap(waterfall, source, destination, paint)
        if (firstRow > 0) {
            source.set(left, 0, right, firstRow)
            destination.set(graph.left, segment, graph.right, bottom)
            canvas.drawBitmap(waterfall, source, destination, paint)
        }
    }

    private fun xFor(window: SpectrumWindow, frequency: Long): Float =
        graph.left + graph.width() * ((frequency - window.low) / window.width).toFloat()

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (frame == null) return super.onTouchEvent(event)
        scaling.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                previousX = event.x
                dragged = false
                multiplePointers = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                multiplePointers = true
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> if (!multiplePointers && graph.width() > 0) {
                val dx = abs(event.x - downX)
                val dy = abs(event.y - downY)
                if (!dragged && dx > slop && dx > dy) {
                    dragged = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (dragged) {
                    viewport.drag(((event.x - previousX) / graph.width()).toDouble())
                    previousX = event.x
                    navigated()
                }
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (!dragged && !multiplePointers && abs(event.y - downY) <= slop) {
                    tapX = event.x
                    performClick()
                }
            }
            MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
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

    private companion object {
        const val WATERFALL_EMPTY = 0xFF08192F.toInt()

        fun waterfallColor(level: Int): Int = when (level) {
            in 0..80 -> Color.rgb(8 + level / 10, 25 + level / 7, 47 + level)
            in 81..165 -> {
                val weight = level - 80
                Color.rgb(16 + weight / 7, 36 + weight * 2, 127 + weight)
            }
            else -> {
                val weight = level - 165
                Color.rgb(minOf(255, 28 + weight * 3), 206 + weight / 4, 212 - weight * 2)
            }
        }
    }
}

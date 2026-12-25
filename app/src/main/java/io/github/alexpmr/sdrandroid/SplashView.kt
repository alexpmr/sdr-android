package io.github.alexpmr.sdrandroid

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import kotlin.math.roundToInt

internal const val SPLASH_WHITE = 0xFFFFFFFF.toInt()
internal const val SPLASH_MUTED = 0xFFB4C7E5.toInt()

internal class SplashView(context: Context) : View(context) {
    private val artwork = requireNotNull(context.getDrawable(R.drawable.splash_art))
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val version = "v" + context.packageManager.getPackageInfo(context.packageName, 0).versionName
    /** Dia em que a versão foi gerada, posto pela compilação. */
    private val date = "(${context.getString(R.string.version_date)})"
    private val barRadius = context.dp(2).toFloat()
    private var progress = 0f

    init {
        setBackgroundResource(R.color.launch_background)
        contentDescription = "${context.getString(R.string.app_name)} $version $date"
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    fun setProgress(value: Float) {
        progress = value.coerceIn(0f, 1f)
        invalidate()
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        if (width == 0 || height == 0) return

        // Use the blank top margin in landscape to keep the waterfall and progress bar visible.
        val landscape = width > height
        val visibleFraction = if (landscape) 0.80f else 1f
        val artworkCenter = if (landscape) 0.58f else 0.50f
        val scale = minOf(
            width.toFloat() / artwork.intrinsicWidth,
            height / (artwork.intrinsicHeight * visibleFraction)
        )
        val imageWidth = (artwork.intrinsicWidth * scale).roundToInt()
        val imageHeight = (artwork.intrinsicHeight * scale).roundToInt()
        val left = (width - imageWidth) / 2
        val top = (height / 2f - imageHeight * artworkCenter).roundToInt()
        artwork.setBounds(left, top, left + imageWidth, top + imageHeight)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        artwork.draw(canvas)

        val bounds = artwork.bounds
        val barWidth = minOf(context.dp(126).toFloat(), bounds.width() * 0.28f)
        val left = bounds.exactCenterX() - barWidth / 2
        val center = bounds.top + bounds.height() * 0.923f
        val top = center - barRadius
        val bottom = center + barRadius

        paint.color = 0xFF233E63.toInt()
        canvas.drawRoundRect(left, top, left + barWidth, bottom, barRadius, barRadius, paint)
        paint.color = 0xFF05C9F7.toInt()
        canvas.drawRoundRect(left, top, left + barWidth * progress, bottom, barRadius, barRadius, paint)

        paint.color = SPLASH_MUTED
        val sp = resources.displayMetrics.scaledDensity
        paint.textSize = 10 * sp
        val dateWidth = paint.measureText(date)
        paint.textSize = 13 * sp
        val gap = 4 * sp
        val versionWidth = paint.measureText(version)
        val start = bounds.exactCenterX() - (versionWidth + gap + dateWidth) / 2
        val baseline = bottom + context.dp(8) - paint.ascent()
        canvas.drawText(version, start, baseline, paint)
        paint.textSize = 10 * sp
        canvas.drawText(date, start + versionWidth + gap, baseline, paint)
    }
}

internal fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

package io.github.alexpmr.sdrandroid

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

internal data class SstvScan(val startMs: Double, val durationMs: Double)

private fun martin(scan: Double) = (0..2).map { SstvScan(5.434 + it * (scan + 0.572), scan) }
private fun scottie(scan: Double) = listOf(
    SstvScan(1.5, scan), SstvScan(3 + scan, scan), SstvScan(13.5 + 2 * scan, scan)
)

internal enum class SstvMode(
    val vis: Int, val label: String, val width: Int, val height: Int,
    val lineMs: Double, val syncEndMs: Double, val syncMs: Double,
    val scans: List<SstvScan>, val initialMs: Double = 0.0
) {
    ROBOT_36(8, "Robot 36", 320, 240, 150.0, 9.0, 9.0,
        listOf(SstvScan(12.0, 88.0), SstvScan(106.0, 44.0))),
    ROBOT_72(12, "Robot 72", 320, 240, 300.0, 9.0, 9.0,
        listOf(SstvScan(12.0, 138.0), SstvScan(156.0, 69.0), SstvScan(231.0, 69.0))),
    MARTIN_1(44, "Martin M1", 320, 256, 446.446, 4.862, 4.862, martin(146.432)),
    MARTIN_2(40, "Martin M2", 320, 256, 226.798, 4.862, 4.862, martin(73.216)),
    SCOTTIE_1(60, "Scottie S1", 320, 256, 428.22, 288.48, 9.0, scottie(138.240), 9.0),
    SCOTTIE_2(56, "Scottie S2", 320, 256, 277.692, 188.128, 9.0, scottie(88.064), 9.0),
    PD_120(95, "PD120", 640, 496, 508.48, 20.0, 20.0,
        (0..3).map { SstvScan(22.08 + it * 121.6, 121.6) });
}

internal sealed interface SstvEvent {
    data class Unsupported(val vis: Int) : SstvEvent

    // Pixels belong to the decoder. Copy them before handing off to another thread.
    data class Image(val mode: SstvMode, val pixels: IntArray, val rows: Int, val complete: Boolean) : SstvEvent
}

internal class SstvDecoder(inputRate: Int, private val onEvent: (SstvEvent) -> Unit) {
    private val tones = SstvTones(inputRate)
    private val rate = tones.rate
    private val history = FloatArray(32_768) { Float.NaN }
    private var tick = -1L

    private var leaderSamples = 0
    private var leaderSum = 0.0
    private var leaderEnd = -1L
    private var offset = 0.0
    private var visStart = -1L
    private var syncStart = -1L
    private var image: ImageState? = null

    fun accept(samples: FloatArray, count: Int = samples.size) {
        require(count in 0..samples.size)
        for (i in 0 until count) {
            // null means the decimator has not reached its next analysis sample.
            val hz = tones.accept(samples[i]) ?: continue
            tick++
            history[tick.toInt() and (history.size - 1)] = hz
            val frame = image
            if (frame == null) detectVis(hz) else decode(frame, hz)
        }
    }

    fun finish() {
        val current = image ?: return
        if (current.syncedStart != null && tick >= current.start() + ticks(current.mode.lineMs - 1.2)) {
            renderLine(current)
        }
        image = null
    }

    private fun detectVis(hz: Float) {
        if (visStart >= 0) {
            val elapsed = tick - visStart
            if (elapsed == ticks(18.0).roundToInt().toLong() && (!hz.isFinite() || abs(hz - offset - 1200) > 85)) {
                // The 10 ms calibration break precedes another leader, not a VIS word.
                visStart = -1
            } else {
                if (elapsed >= ticks(292.0)) readVis()
                return
            }
        }

        if (hz.isFinite() && abs(hz - 1900) < 130) {
            leaderSamples++
            leaderSum += hz
            leaderEnd = -1
        } else {
            if (leaderSamples >= ticks(190.0)) {
                offset = (leaderSum / leaderSamples - 1900).coerceIn(-125.0, 125.0)
                leaderEnd = tick
            }
            leaderSamples = 0
            leaderSum = 0.0
            if (leaderEnd < 0) return
            if (tick - leaderEnd > ticks(8.0)) {
                leaderEnd = -1
            } else if (hz.isFinite() && abs(hz - offset - 1200) <= 65) {
                visStart = tick
                leaderEnd = -1
            }
        }
    }

    private fun readVis() {
        val start = visStart
        visStart = -1
        if (!isVisTone(start, 0, 1200) || !isVisTone(start, 9, 1200)) return
        var bits = 0
        for (index in 0..7) {
            val frequency = visFrequency(start, index + 1) - offset
            val bit = when {
                abs(frequency - 1100) < 65 -> 1
                abs(frequency - 1300) < 65 -> 0
                else -> return
            }
            bits = bits or (bit shl index)
        }
        if (Integer.bitCount(bits) % 2 != 0) return
        val code = bits and 0x7f
        val mode = SstvMode.entries.firstOrNull { it.vis == code }
        if (mode == null) {
            onEvent(SstvEvent.Unsupported(code))
            return
        }
        val frame = ImageState(mode, start + ticks(300.0 + mode.initialMs))
        image = frame
        // The VIS stop tone may continue directly into the first line sync.
        syncStart = start + ticks(270.0).toLong()
        onEvent(SstvEvent.Image(mode, frame.pixels, 0, false))
    }

    private fun isVisTone(start: Long, bit: Int, frequency: Int): Boolean =
        abs(visFrequency(start, bit) - offset - frequency) < 65

    private fun visFrequency(start: Long, bit: Int): Double {
        val center = start + ticks(bit * 30.0 + 15.0).toLong()
        val radius = ticks(5.0).toLong()
        var sum = 0.0
        var count = 0
        for (index in (center - radius)..(center + radius)) {
            val hz = toneAt(index)
            if (hz.isFinite()) {
                sum += hz
                count++
            }
        }
        return if (count >= radius) sum / count else Double.NaN
    }

    private fun decode(frame: ImageState, hz: Float) {
        val synced = hz.isFinite() && abs(hz - offset - 1200) <= 100
        if (synced) {
            if (syncStart < 0) syncStart = tick
        } else if (syncStart >= 0) {
            val duration = tick - syncStart
            val mode = frame.mode
            val inferredStart = tick - ticks(mode.syncEndMs)
            val tolerance = if (frame.line == 0) 24.0 else 9.0
            if (duration >= ticks(mode.syncMs * 0.53) &&
                duration <= ticks(mode.syncMs * 1.6 + (if (frame.line == 0) 35.0 else 0.0)) &&
                abs(inferredStart - frame.predictedStart) <= ticks(tolerance)
            ) {
                frame.syncedStart = inferredStart
            }
            syncStart = -1
        }

        if (tick >= frame.start() + ticks(frame.mode.lineMs + 0.6)) {
            renderLine(frame)
            if (frame.line >= frame.lineCount || frame.missedSyncs >= 5) {
                image = null
                syncStart = -1
            }
        }
    }

    private fun renderLine(frame: ImageState) {
        val mode = frame.mode
        val rowStart = frame.start()
        for (channel in mode.scans.indices) {
            val scan = mode.scans[channel]
            val samplesPerPixel = ticks(scan.durationMs) / mode.width
            val first = rowStart + ticks(scan.startMs)
            val plane = frame.channels[channel]
            var previous = if (channel == 0) 16 else 128
            for (x in 0 until mode.width) {
                val frequency = interpolate(first + (x + 0.5) * samplesPerPixel)
                if (frequency.isFinite()) {
                    previous = ((frequency - offset - 1500) * 255 / 800).roundToInt().coerceIn(0, 255)
                }
                plane[x] = previous
            }
        }
        val y = frame.line
        val ch = frame.channels
        when (mode) {
            SstvMode.ROBOT_36 -> if (y % 2 == 0) {
                // The two luma rows share R–Y from the even row and B–Y from the odd row.
                val pending = checkNotNull(frame.robotPair)
                ch[0].copyInto(pending[0])
                ch[1].copyInto(pending[1])
                writeYcc(frame, y, pending[0], pending[1], pending[2])
            } else {
                val pending = checkNotNull(frame.robotPair)
                ch[1].copyInto(pending[2])
                writeYcc(frame, y - 1, pending[0], pending[1], ch[1])
                writeYcc(frame, y, ch[0], pending[1], ch[1])
            }
            SstvMode.ROBOT_72 -> writeYcc(frame, y, ch[0], ch[1], ch[2])
            SstvMode.PD_120 -> {
                writeYcc(frame, y * 2, ch[0], ch[1], ch[2])
                writeYcc(frame, y * 2 + 1, ch[3], ch[1], ch[2])
            }
            else -> for (x in 0 until mode.width) {
                frame.pixels[y * mode.width + x] = rgb(ch[2][x], ch[0][x], ch[1][x])
            }
        }
        frame.missedSyncs = if (frame.syncedStart == null) frame.missedSyncs + 1 else 0
        frame.predictedStart = rowStart + ticks(mode.lineMs)
        frame.syncedStart = null
        frame.line++
        val rows = if (mode == SstvMode.PD_120) frame.line * 2 else frame.line
        onEvent(SstvEvent.Image(mode, frame.pixels, rows, rows == mode.height))
    }

    private fun writeYcc(frame: ImageState, row: Int, y: IntArray, cr: IntArray, cb: IntArray) {
        for (x in y.indices) {
            val luma = (y[x] - 16) * 298
            val r = cr[x] - 128
            val b = cb[x] - 128
            frame.pixels[row * frame.mode.width + x] = rgb(
                (luma + 409 * r + 128) shr 8,
                (luma - 208 * r - 100 * b + 128) shr 8,
                (luma + 516 * b + 128) shr 8
            )
        }
    }

    private fun rgb(r: Int, g: Int, b: Int): Int = (0xff shl 24) or
        (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    private fun ticks(ms: Double) = ms * rate / 1000

    private fun toneAt(index: Long): Float =
        if (index < 0 || index > tick || tick - index >= history.size) Float.NaN
        else history[index.toInt() and (history.size - 1)]

    private fun interpolate(position: Double): Double {
        val left = floor(position).toLong()
        val a = toneAt(left)
        val b = toneAt(left + 1)
        if (!a.isFinite()) return b.toDouble()
        if (!b.isFinite()) return a.toDouble()
        return a + (b - a) * (position - left)
    }

    private class ImageState(val mode: SstvMode, var predictedStart: Double) {
        val pixels = IntArray(mode.width * mode.height) { 0xff000000.toInt() }
        val channels = Array(mode.scans.size) { IntArray(mode.width) }
        val robotPair = if (mode == SstvMode.ROBOT_36)
            Array(3) { IntArray(mode.width) { 128 } } else null
        val lineCount = if (mode == SstvMode.PD_120) mode.height / 2 else mode.height
        var syncedStart: Double? = null
        var missedSyncs = 0
        var line = 0
        fun start() = syncedStart ?: predictedStart
    }
}

private class SstvTones(private val inputRate: Int) {
    val rate = minOf(inputRate, 12_000)
    private val stepI = cos(-2 * PI * 1900 / inputRate)
    private val stepQ = sin(-2 * PI * 1900 / inputRate)
    private val alpha = 1 - exp(-2 * PI * 1000 / inputRate)
    private val iLow = DoubleArray(4)
    private val qLow = DoubleArray(4)
    private var i = 1.0
    private var q = 0.0
    private var lastI = 0.0
    private var lastQ = 0.0
    private var clock = 0
    private var sinceTick = 0
    private var samples = 0

    init { require(inputRate in 8_000..96_000) }

    fun accept(sample: Float): Float? {
        val real = i * sample
        val imaginary = q * sample
        val nextI = i * stepI - q * stepQ
        q = i * stepQ + q * stepI
        i = nextI
        if (++samples == 4096) {
            val norm = sqrt(i * i + q * q)
            i /= norm
            q /= norm
            samples = 0
        }
        var filteredI = real
        var filteredQ = imaginary
        for (index in iLow.indices) {
            iLow[index] += alpha * (filteredI - iLow[index])
            qLow[index] += alpha * (filteredQ - qLow[index])
            filteredI = iLow[index]
            filteredQ = qLow[index]
        }
        clock += rate
        sinceTick++
        if (clock < inputRate) return null
        clock -= inputRate
        val valid = filteredI * filteredI + filteredQ * filteredQ >= 2e-7 &&
            lastI * lastI + lastQ * lastQ >= 2e-7
        val difference = atan2(filteredQ * lastI - filteredI * lastQ, filteredI * lastI + filteredQ * lastQ)
        val hz = if (valid) (1900 + difference * inputRate / (2 * PI * sinceTick)).toFloat() else Float.NaN
        lastI = filteredI
        lastQ = filteredQ
        sinceTick = 0
        return hz
    }
}

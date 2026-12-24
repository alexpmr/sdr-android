package io.github.alexpmr.sdrandroid

import kotlin.math.floor
import kotlin.math.roundToInt

/** Paletas do app para PC, mais a original deste app. */
internal enum class WaterfallPalette(val label: String, private vararg val stops: Pair<Float, Int>) {
    PT2VHF("PT2VHF", 0f to 0x08192F, 0.32f to 0x10247F, 0.65f to 0x1CCED4, 1f to 0xFFE420),
    KIWI(
        "Kiwi", 0f to 0x000000, 0.15f to 0x000050, 0.35f to 0x003CC8, 0.55f to 0x00C8DC,
        0.72f to 0xF0F000, 0.88f to 0xFF6E00, 1f to 0xFF0000
    ),
    SDR_SHARP(
        "SDR#", 0f to 0x000020, 0.25f to 0x0000FF, 0.45f to 0x00FFFF, 0.6f to 0x00FF00,
        0.8f to 0xFFFF00, 1f to 0xFF0000
    ),
    PHOSPHOR("Fósforo", 0f to 0x000800, 0.5f to 0x008C1E, 0.85f to 0x78FF78, 1f to 0xE6FFE6),
    AMBER("Âmbar", 0f to 0x0A0400, 0.5f to 0x964600, 0.85f to 0xFFAA28, 1f to 0xFFF0C8),
    GRAY("Cinza", 0f to 0x000000, 1f to 0xFFFFFF),
    INFERNO("Inferno", 0f to 0x000004, 0.25f to 0x57106E, 0.5f to 0xBC3754, 0.75f to 0xF98E09, 1f to 0xFCFFA4);

    /** Cor opaca para uma intensidade de 0 a 1. */
    fun color(intensity: Float): Int {
        val value = intensity.coerceIn(0f, 1f)
        val upper = stops.indexOfFirst { value <= it.first }.coerceAtLeast(1)
        val (start, from) = stops[upper - 1]
        val (end, to) = stops[upper]
        val weight = ((value - start) / (end - start)).coerceIn(0f, 1f)
        fun channel(shift: Int): Int {
            val a = from shr shift and 255
            val b = to shr shift and 255
            return (a + (b - a) * weight).roundToInt() shl shift
        }
        return 0xFF shl 24 or channel(16) or channel(8) or channel(0)
    }
}

/** Faixa em dBFS representada pelas cores e pela altura do gráfico. */
internal data class WaterfallLevels(val floorDb: Float, val topDb: Float) {
    val spanDb get() = topDb - floorDb

    /** De 0 a 100. Mais brilho abaixa o piso; mais contraste estreita a faixa. */
    val brightness get() = ((MAX_FLOOR - floorDb) / (MAX_FLOOR - MIN_FLOOR) * 100).roundToInt().coerceIn(0, 100)
    val contrast get() = ((MAX_SPAN - spanDb) / (MAX_SPAN - MIN_SPAN) * 100).roundToInt().coerceIn(0, 100)

    /** Aproxima-se aos poucos do ajuste automático, para as cores não piscarem. */
    fun toward(target: WaterfallLevels, weight: Float) = WaterfallLevels(
        floorDb + (target.floorDb - floorDb) * weight, topDb + (target.topDb - topDb) * weight
    )

    companion object {
        private const val MIN_FLOOR = -140f
        private const val MAX_FLOOR = -30f
        private const val MIN_SPAN = 15f
        private const val MAX_SPAN = 120f

        fun of(brightness: Int, contrast: Int): WaterfallLevels {
            val floorDb = MAX_FLOOR + (MIN_FLOOR - MAX_FLOOR) * brightness / 100
            return WaterfallLevels(floorDb, floorDb + MAX_SPAN + (MIN_SPAN - MAX_SPAN) * contrast / 100)
        }

        /** O mesmo critério do app para PC: piso no percentil 20 e teto acima do sinal mais forte. */
        fun automatic(spectrum: FloatArray): WaterfallLevels {
            val sorted = spectrum.copyOf().apply { sort() }
            val floorDb = sorted[(sorted.lastIndex * 0.2f).toInt()] - 8f
            val topDb = sorted[(sorted.lastIndex * 0.998f).toInt()] + 8f
            return WaterfallLevels(floorDb, maxOf(topDb, floorDb + 38f))
        }
    }
}

/**
 * Linhas do waterfall em dB, cada uma com o centro em que foi recebida. Assim a troca de centro desloca
 * o histórico em vez de apagá-lo, e as cores podem mudar depois da recepção.
 */
internal class WaterfallHistory(val height: Int) {
    private var bins = 0
    private var rate = 0
    private var levels = ByteArray(0)
    private val centers = LongArray(height)
    private var newest = 0
    var count = 0
        private set

    fun clear() {
        count = 0
    }

    fun add(spectrum: FloatArray, center: Long, rate: Int) {
        if (spectrum.size != bins || rate != this.rate) {
            bins = spectrum.size
            this.rate = rate
            levels = ByteArray(bins * height)
            count = 0
        }
        newest = if (newest == 0) height - 1 else newest - 1
        centers[newest] = center
        val start = newest * bins
        for (bin in 0 until bins) {
            levels[start + bin] = ((spectrum[bin] + LOWEST_DB) * 2).toInt().coerceIn(0, 255).toByte()
        }
        count = minOf(count + 1, height)
    }

    /** Pinta a janela em [pixels], com a linha mais nova em cima e o sinal mais forte de cada coluna. */
    fun paint(window: SpectrumWindow, colors: IntArray, empty: Int, pixels: IntArray, width: Int) {
        pixels.fill(empty)
        if (bins == 0) return
        val binHz = rate.toDouble() / bins
        val columnBins = window.width / width / binHz
        for (line in 0 until count) {
            val row = (newest + line) % height
            val first = (window.low - (centers[row] - rate / 2.0)) / binHz
            for (column in 0 until width) {
                val from = floor(first + column * columnBins).toInt()
                val to = maxOf(from, floor(first + (column + 1) * columnBins).toInt() - 1)
                if (from < 0 || to >= bins) continue
                var strongest = 0
                for (bin in from..to) strongest = maxOf(strongest, levels[row * bins + bin].toInt() and 255)
                pixels[line * width + column] = colors[strongest]
            }
        }
    }

    companion object {
        private const val LOWEST_DB = 127.5f

        /** Cor de cada nível guardado, em passos de meio dB. */
        fun colors(palette: WaterfallPalette, levels: WaterfallLevels) = IntArray(256) {
            palette.color((it / 2f - LOWEST_DB - levels.floorDb) / levels.spanDb)
        }
    }
}

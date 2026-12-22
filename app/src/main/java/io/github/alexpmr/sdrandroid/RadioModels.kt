package io.github.alexpmr.sdrandroid

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

internal const val MIN_FREQUENCY = 100_000L
internal const val MAX_FREQUENCY = 2_000_000_000L
internal const val AUDIO_RATE = 48_000

internal enum class RadioMode(val label: String, val step: Long, val low: Int, val high: Int) {
    NFM("NFM", 5_000, -7_000, 7_000),
    WFM("WFM", 100_000, -90_000, 90_000),
    AM("AM", 1_000, -5_000, 5_000),
    USB("USB", 100, 280, 3_000),
    LSB("LSB", 100, -3_000, -280),
    CW("CW", 100, -400, 400);
}

internal data class Tuning(
    val frequency: Long = 145_430_000,
    val mode: RadioMode = RadioMode.NFM,
    val volume: Float = 0.55f,
    val squelch: Float? = null
)

internal data class Preset(val name: String, val frequency: Long, val mode: RadioMode)

internal val DEMO_PRESETS = listOf(
    Preset("2 m · NFM", 145_430_000, RadioMode.NFM),
    Preset("FM · 98,1", 98_100_000, RadioMode.WFM),
    Preset("AM", 145_650_000, RadioMode.AM),
    Preset("USB", 145_250_000, RadioMode.USB),
    Preset("LSB", 145_305_000, RadioMode.LSB),
    Preset("CW", 145_800_000, RadioMode.CW)
)

internal data class RadioFrame(
    val center: Long,
    val rate: Int,
    val spectrum: FloatArray,
    val levelDb: Float,
    val squelchOpen: Boolean
)

/** Centro da captura, deslocado para tirar o canal de cima do pico de DC do dongle. */
internal fun captureCenter(frequency: Long): Long = (frequency - 15_000).coerceAtLeast(MIN_FREQUENCY)

internal data class Endpoint(val host: String, val port: Int)

internal fun parseFrequencyMhz(value: String): Long? = runCatching {
    BigDecimal(value.trim().replace(',', '.'))
        .movePointRight(6)
        .setScale(0, RoundingMode.HALF_UP)
        .longValueExact()
}.getOrNull()?.takeIf { it in MIN_FREQUENCY..MAX_FREQUENCY }

internal fun mhz(frequency: Long, places: Int = 6): String =
    String.format(Locale.forLanguageTag("pt-BR"), "%.${places}f", frequency / 1e6)

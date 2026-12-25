package io.github.alexpmr.sdrandroid

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

internal const val MIN_FREQUENCY = 100_000L
internal const val MAX_FREQUENCY = 2_000_000_000L
internal const val AUDIO_RATE = 48_000

internal enum class RadioMode(
    val label: String,
    val step: Long,
    val low: Int,
    val high: Int,
    val widths: List<Int>
) {
    NFM("NFM", 5_000, -7_000, 7_000, listOf(8_000, 11_000, 14_000, 16_000)),
    WFM("WFM", 100_000, -90_000, 90_000, listOf(120_000, 150_000, 180_000)),
    AM("AM", 1_000, -5_000, 5_000, listOf(3_000, 6_000, 10_000, 12_000)),
    USB("USB", 100, 280, 3_000, listOf(1_800, 2_400, 2_720, 3_000)),
    LSB("LSB", 100, -3_000, -280, listOf(1_800, 2_400, 2_720, 3_000)),
    CW("CW", 100, -400, 400, listOf(100, 250, 500, 800)),
    DSB("DSB", 100, -3_000, 3_000, listOf(4_000, 6_000)),
    RAW("RAW", 1_000, -12_000, 12_000, listOf(24_000));

    val defaultWidth get() = high - low

    /** Faixa do filtro em relação à portadora. USB e LSB crescem para longe dela. */
    fun passband(width: Int = defaultWidth): IntRange = when (this) {
        USB -> low..low + width
        LSB -> high - width..high
        else -> -width / 2..width / 2
    }
}

internal data class Tuning(
    val frequency: Long = 145_430_000,
    val mode: RadioMode = RadioMode.NFM,
    val volume: Float = 0.55f,
    val squelch: Float? = null,
    val width: Int = mode.defaultWidth,
    /** Squelch pouco acima do ruído medido no espectro. Tem precedência sobre [squelch]. */
    val autoSquelch: Boolean = false
) {
    val passband get() = mode.passband(width)
}

internal data class Preset(val name: String, val frequency: Long, val mode: RadioMode)

internal val DEMO_PRESETS = listOf(
    Preset("2 m · NFM", 145_430_000, RadioMode.NFM),
    Preset("FM · 98,1", 98_100_000, RadioMode.WFM),
    Preset("AM", 145_650_000, RadioMode.AM),
    Preset("USB", 145_250_000, RadioMode.USB),
    Preset("LSB", 145_305_000, RadioMode.LSB),
    Preset("CW", 145_800_000, RadioMode.CW),
    Preset("DSB", 145_720_000, RadioMode.DSB)
)

internal data class RadioFrame(
    val center: Long,
    val rate: Int,
    val spectrum: FloatArray,
    val levelDb: Float,
    val squelchOpen: Boolean,
    val scale: SpectrumScale = SpectrumScale.RF,
    /** Falso quando o VFO ficou fora do IQ recebido, ao arrastar o gráfico para longe dele. */
    val tuned: Boolean = true
)

/** Unidade e limites do gráfico: rádio em MHz ou áudio em Hz. */
internal enum class SpectrumScale(val unit: String, val range: LongRange) {
    RF("MHz", MIN_FREQUENCY..MAX_FREQUENCY),
    AUDIO("Hz", 0L..AUDIO_RATE / 2L);

    fun number(frequency: Long, places: Int): String =
        if (this == RF) mhz(frequency, places) else String.format(Locale.forLanguageTag("pt-BR"), "%,d", frequency)

    fun label(frequency: Long, places: Int = 6): String = "${number(frequency, places)} $unit"
}

internal enum class SourceKind { MICROPHONE, SIMULATOR, USB, RTL_TCP, FILE }

/**
 * Fonte ao abrir o app. A escolha salva só vale se ainda puder funcionar; sem ela, usa o SDR conectado,
 * o servidor já configurado ou, na falta dos dois, o microfone.
 */
internal fun chooseSource(saved: SourceKind?, endpoint: Endpoint?, sdrConnected: Boolean): SourceKind = when {
    saved == SourceKind.MICROPHONE || saved == SourceKind.SIMULATOR -> saved
    saved == SourceKind.RTL_TCP && endpoint != null -> saved
    sdrConnected -> SourceKind.USB
    endpoint != null -> SourceKind.RTL_TCP
    else -> SourceKind.MICROPHONE
}

/** Centro da captura, deslocado para tirar o canal de cima do pico de DC do dongle. */
internal fun captureCenter(frequency: Long): Long = (frequency - 15_000).coerceAtLeast(MIN_FREQUENCY)

internal data class Endpoint(val host: String, val port: Int)

internal fun parseFrequencyMhz(value: String): Long? = runCatching {
    BigDecimal(value.trim().replace(',', '.'))
        .movePointRight(6)
        .setScale(0, RoundingMode.HALF_UP)
        .longValueExact()
}.getOrNull()?.takeIf { it in MIN_FREQUENCY..MAX_FREQUENCY }

internal fun parseAudioHz(value: String): Long? =
    value.trim().replace(".", "").toLongOrNull()?.takeIf { it in SpectrumScale.AUDIO.range }

internal fun mhz(frequency: Long, places: Int = 6): String =
    String.format(Locale.forLanguageTag("pt-BR"), "%.${places}f", frequency / 1e6)

package io.github.alexpmr.sdrandroid

import java.math.BigDecimal
import kotlin.math.roundToLong

/** Faixa do plano de bandas do app para PC, com o ponto de partida ao selecioná-la. */
internal data class Band(
    val name: String,
    val range: LongRange,
    val mode: RadioMode,
    val step: Long,
    val start: Long
)

/** Um terço de 25 kHz, o espaçamento aeronáutico, não cabe em Hz inteiros. */
internal const val AIR_STEP = 8_333L

internal val BANDS = listOf(
    Band("160 m", 1_800_000L..2_000_000L, RadioMode.LSB, 100, 1_850_000),
    Band("80 m", 3_500_000L..4_000_000L, RadioMode.LSB, 100, 3_750_000),
    Band("60 m", 5_351_500L..5_366_500L, RadioMode.USB, 100, 5_357_000),
    Band("40 m", 7_000_000L..7_300_000L, RadioMode.LSB, 100, 7_100_000),
    Band("30 m", 10_100_000L..10_150_000L, RadioMode.USB, 100, 10_120_000),
    Band("20 m", 14_000_000L..14_350_000L, RadioMode.USB, 100, 14_200_000),
    Band("17 m", 18_068_000L..18_168_000L, RadioMode.USB, 100, 18_130_000),
    Band("15 m", 21_000_000L..21_450_000L, RadioMode.USB, 100, 21_200_000),
    Band("12 m", 24_890_000L..24_990_000L, RadioMode.USB, 100, 24_940_000),
    Band("11 m PX", 26_965_000L..27_405_000L, RadioMode.AM, 10_000, 27_185_000),
    Band("10 m", 28_000_000L..29_700_000L, RadioMode.USB, 100, 28_400_000),
    Band("6 m", 50_000_000L..54_000_000L, RadioMode.USB, 1_000, 50_110_000),
    Band("FM", 76_000_000L..108_000_000L, RadioMode.WFM, 100_000, 98_100_000),
    Band("Aviação", 108_000_000L..137_000_000L, RadioMode.AM, AIR_STEP, 121_500_000),
    Band("Meteo", 137_000_000L..138_000_000L, RadioMode.WFM, 1_000, 137_100_000),
    Band("2 m", 144_000_000L..148_000_000L, RadioMode.NFM, 5_000, 146_520_000),
    Band("Marítimo", 156_000_000L..162_050_000L, RadioMode.NFM, 25_000, 156_800_000),
    Band("1,25 m", 220_000_000L..225_000_000L, RadioMode.NFM, 5_000, 223_500_000),
    Band("70 cm", 430_000_000L..440_000_000L, RadioMode.NFM, 12_500, 435_000_000),
    Band("PMR", 462_500_000L..467_750_000L, RadioMode.NFM, 12_500, 462_562_500),
    Band("23 cm", 1_240_000_000L..1_300_000_000L, RadioMode.NFM, 25_000, 1_294_500_000)
)

internal fun bandFor(frequency: Long): Band? = BANDS.firstOrNull { frequency in it.range }

internal val STEPS = listOf<Long>(
    10, 50, 100, 500, 1_000, 2_500, 5_000, 6_250, AIR_STEP, 9_000, 10_000, 12_500, 25_000, 50_000, 100_000
)

/** Passo automático: o da banda, no modo habitual dela, ou o do modo. */
internal fun defaultStep(tuning: Tuning): Long =
    bandFor(tuning.frequency)?.takeIf { it.mode == tuning.mode }?.step ?: tuning.mode.step

internal fun stepFrequency(frequency: Long, step: Long, direction: Int): Long =
    if (step == AIR_STEP) ((frequency * 3 / 25_000.0).roundToLong() + direction) * 25_000 / 3
    else frequency + direction * step

/** Arredonda o toque no gráfico, sem saltar canais que não são múltiplos do passo da banda. */
internal fun snapFrequency(raw: Double, step: Long, mode: RadioMode): Long {
    if (step == AIR_STEP) return (raw * 3 / 25_000).roundToLong() * 25_000 / 3
    val grid = minOf(step, mode.step)
    return (raw / grid).roundToLong() * grid
}

/** Largura ou passo: 2,72 kHz, 12,5 kHz, 100 Hz. */
internal fun hertz(value: Long): String =
    if (value < 1_000) "$value Hz"
    else BigDecimal(value).movePointLeft(3).setScale(2, java.math.RoundingMode.HALF_UP)
        .stripTrailingZeros().toPlainString().replace('.', ',') + " kHz"

/** Frequência guardada pelo operador, na banda, no outro VFO ou na lista de memórias. */
internal data class Memory(val name: String, val frequency: Long, val mode: RadioMode, val width: Int? = null) {
    fun encode(): String = "$frequency;${mode.name};${width ?: ""};${name.replace('\n', ' ')}"

    companion object {
        fun decode(text: String): Memory? {
            val parts = text.split(';', limit = 4)
            if (parts.size < 4) return null
            val mode = RadioMode.entries.firstOrNull { it.name == parts[1] } ?: return null
            val frequency = parts[0].toLongOrNull()?.takeIf { it in MIN_FREQUENCY..MAX_FREQUENCY } ?: return null
            return Memory(parts[3], frequency, mode, parts[2].toIntOrNull()?.takeIf { it in mode.widths })
        }

        fun decodeAll(text: String): List<Memory> = text.lines().mapNotNull(::decode)
    }
}

/** Exemplos iniciais, os mesmos do app para PC. */
internal val DEFAULT_MEMORIES = listOf(
    Memory("APRS Brasil", 145_570_000, RadioMode.NFM),
    Memory("ISS voz", 145_800_000, RadioMode.NFM),
    Memory("ISS APRS", 145_825_000, RadioMode.NFM),
    Memory("Chamada 2 m", 146_520_000, RadioMode.NFM),
    Memory("Emergência aérea", 121_500_000, RadioMode.AM),
    Memory("Marítimo canal 16", 156_800_000, RadioMode.NFM)
)

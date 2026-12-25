package io.github.alexpmr.sdrandroid

import java.math.BigDecimal
import java.util.Locale

/** Memórias no CSV do CHIRP. Duas colunas a mais guardam o modo e o filtro que o CHIRP não tem. */
internal object MemoryCsv {
    private val FIELDS = listOf(
        "Location", "Name", "Frequency", "Duplex", "Offset", "Tone", "rToneFreq", "cToneFreq", "DtcsCode",
        "DtcsPolarity", "Mode", "TStep", "Skip", "Comment", "URCALL", "RPT1CALL", "RPT2CALL", "SdrMode", "SdrWidth"
    )
    private const val MAX_ROWS = 2_000

    fun write(memories: List<Memory>): String = buildString {
        append(FIELDS.joinToString(",")).append("\r\n")
        memories.forEachIndexed { index, memory ->
            val width = memory.width ?: memory.mode.defaultWidth
            val mode = when (memory.mode) {
                RadioMode.NFM -> if (width <= 11_000) "NFM" else "FM"
                RadioMode.DSB, RadioMode.RAW -> "AM"
                else -> memory.mode.name
            }
            val row = listOf(
                "$index", memory.name, String.format(Locale.ROOT, "%.6f", memory.frequency / 1e6), "", "0.000000", "",
                "88.5", "88.5", "023", "NN", mode, "5.00", "", "", "", "", "", memory.mode.name, memory.width?.toString().orEmpty()
            )
            append(row.joinToString(",", transform = ::quote)).append("\r\n")
        }
    }

    /** Linhas sem frequência válida são ignoradas. */
    fun read(text: String): List<Memory> {
        val rows = parse(text.removePrefix("\uFEFF"))
        val header = rows.firstOrNull()?.map { it.trim().lowercase(Locale.ROOT) }.orEmpty()
        require("frequency" in header) { "Este arquivo não é um CSV do CHIRP: falta a coluna Frequency." }
        return rows.drop(1).take(MAX_ROWS).mapNotNull { row ->
            fun field(name: String) = row.getOrNull(header.indexOf(name))?.trim().orEmpty()
            val frequency = runCatching {
                BigDecimal(field("frequency").replace(',', '.')).movePointRight(6).toLong()
            }.getOrNull()?.takeIf { it in MIN_FREQUENCY..MAX_FREQUENCY } ?: return@mapNotNull null
            val saved = RadioMode.entries.firstOrNull { it.name == field("sdrmode").uppercase(Locale.ROOT) }
            val chirp = field("mode").uppercase(Locale.ROOT)
            val mode = saved ?: when (chirp) {
                "NAM" -> RadioMode.AM
                "CWR", "NCW" -> RadioMode.CW
                else -> RadioMode.entries.firstOrNull { it.name == chirp } ?: RadioMode.NFM
            }
            val width = if (saved != null) field("sdrwidth").toIntOrNull()?.takeIf { it in saved.widths }
                else if (chirp == "NFM") 11_000 else null
            val name = field("name").ifEmpty { field("comment") }.replace(Regex("\\s+"), " ")
            Memory(name.ifEmpty { "${mhz(frequency, 4)} MHz" }, frequency, mode, width)
        }
    }

    private fun quote(value: String) =
        if (value.any { it in ",\"\r\n" }) "\"${value.replace("\"", "\"\"")}\"" else value

    private fun parse(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        // Excel em português separa as colunas com ponto e vírgula.
        val first = text.lineSequence().firstOrNull().orEmpty()
        val separator = if (first.count { it == ';' } > first.count { it == ',' }) ';' else ','
        fun endField() {
            row += field.toString()
            field.clear()
        }
        fun endRow() {
            endField()
            if (row.any(String::isNotBlank)) rows += row
            row = mutableListOf()
        }
        var index = 0
        while (index < text.length) {
            val char = text[index++]
            when {
                quoted && char == '"' && text.getOrNull(index) == '"' -> { field.append('"'); index++ }
                char == '"' -> quoted = !quoted
                quoted -> field.append(char)
                char == separator -> endField()
                char == '\n' -> endRow()
                char != '\r' -> field.append(char)
            }
        }
        endRow()
        return rows
    }
}

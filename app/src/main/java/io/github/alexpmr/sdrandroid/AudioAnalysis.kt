package io.github.alexpmr.sdrandroid

import java.io.Closeable
import kotlin.math.log10

/** Entrada de áudio mono em ponto flutuante. É aberta, lida e fechada na mesma thread. */
internal interface AudioInput : Closeable {
    val rate: Int
    /** Espera por áudio e devolve quantas amostras foram escritas em [samples]. */
    fun read(samples: FloatArray): Int
}

/** Transforma o áudio em quadros de espectro de 0 Hz até a metade da taxa de amostragem. */
internal class AudioAnalyzer(private val rate: Int) {
    private val fft = SpectrumFft(FFT_SIZE)
    private val history = FloatArray(FFT_SIZE)
    private val ordered = FloatArray(FFT_SIZE)
    private val quadrature = FloatArray(FFT_SIZE)
    private val hop = rate / FRAMES_PER_SECOND
    private var cursor = 0
    private var pending = 0
    private var power = 0.0
    private var zeros = 0

    /** O Android entrega só zeros quando o microfone está bloqueado para o app. */
    val muted get() = zeros >= rate * 3

    fun accept(samples: FloatArray, count: Int, onFrame: (RadioFrame) -> Unit) {
        for (index in 0 until count) {
            val sample = samples[index]
            history[cursor] = sample
            cursor = (cursor + 1) % FFT_SIZE
            power += sample * sample
            if (sample != 0f) zeros = 0 else if (!muted) zeros++
            if (++pending == hop) {
                onFrame(frame())
                pending = 0
                power = 0.0
            }
        }
    }

    private fun frame(): RadioFrame {
        history.copyInto(ordered, 0, cursor)
        history.copyInto(ordered, FFT_SIZE - cursor, 0, cursor)
        val both = fft.measure(ordered, quadrature)
        // O áudio é real: metade da energia de cada tom fica nas frequências negativas.
        val spectrum = FloatArray(FFT_SIZE / 2) { both[FFT_SIZE / 2 + it] + 6.02f }
        val level = (10 * log10(power / hop + 1e-12)).toFloat()
        return RadioFrame(rate / 4L, rate / 2, spectrum, level, true, SpectrumScale.AUDIO)
    }

    companion object {
        const val FFT_SIZE = 4_096
        const val FRAMES_PER_SECOND = 15

        /** Tom mais forte acima de 30 Hz, com interpolação entre os pontos da FFT. */
        fun peak(frame: RadioFrame): Long {
            val levels = frame.spectrum
            val binHz = frame.rate.toDouble() / levels.size
            var top = maxOf(1, (30 / binHz).toInt() + 1)
            for (bin in top until levels.lastIndex) if (levels[bin] > levels[top]) top = bin
            val left = levels[top - 1]
            val right = levels[top + 1]
            val curve = left - 2 * levels[top] + right
            val shift = if (curve < 0) ((left - right) / (2 * curve)).coerceIn(-0.5f, 0.5f) else 0f
            return Math.round((top + shift) * binHz)
        }
    }
}

package io.github.alexpmr.sdrandroid

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import java.io.Closeable
import java.io.EOFException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.math.abs

internal class ReceiverEngine(
    private val source: IqSource,
    initial: Tuning,
    private val onConnected: () -> Unit,
    private val onFrame: (RadioFrame) -> Unit,
    private val onError: (String) -> Unit,
    private val onAudio: (FloatArray, Int, Long, RadioMode) -> Unit
) : Closeable {
    @Volatile var tuning: Tuning = initial
    @Volatile private var closed = false
    private val worker = Thread(::run, "PT2VHF-IQ")

    fun start() = worker.start()

    override fun close() {
        closed = true
        runCatching { source.close() }
        worker.interrupt()
    }

    private fun run() {
        try {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
            var current = tuning
            var frequency = current.frequency
            var mode = current.mode
            var width = current.width
            val autoGain = AutoGain()
            var center = captureCenter(frequency)
            source.open(center)

            val rate = source.rate
            val sampleCount = rate / 50
            val i = FloatArray(sampleCount)
            val q = FloatArray(sampleCount)
            val audio = FloatArray(AUDIO_RATE / 50)
            val fft = SpectrumFft()
            var processor = ChannelDsp(rate, frequency - center, mode, width)
            var gate = 0f
            var quietBlocks = 8
            var frameIndex = 0
            onConnected()

            PcmPlayer(source.audioBufferMs).use { player ->
                while (!closed) {
                    current = tuning
                    if (current.frequency != frequency || current.mode != mode || current.width != width) {
                        frequency = current.frequency
                        mode = current.mode
                        width = current.width
                        val passband = current.passband
                        val offsetLimit = rate * 0.46 - maxOf(abs(passband.first), abs(passband.last))
                        if (abs(frequency - center) > offsetLimit) {
                            center = captureCenter(frequency)
                            source.tune(center)
                            // Silence replaces the dropped IQ so the audio cushion is not consumed.
                            audio.fill(0f)
                            repeat(source.settleBlocks) {
                                source.read(i, q)
                                player.write(audio, audio.size)
                            }
                        }
                        processor = ChannelDsp(rate, frequency - center, mode, width)
                        quietBlocks = 8
                    }
                    source.read(i, q)
                    val count = processor.process(i, q, audio)
                    onAudio(audio, count, frequency, mode)
                    if (AutoGain.appliesTo(mode)) autoGain.process(audio, count)
                    val threshold = current.squelch
                    quietBlocks = if (threshold == null || processor.levelDb >= threshold) 0 else minOf(quietBlocks + 1, 8)
                    val isOpen = quietBlocks < 8
                    val targetGain = if (isOpen) current.volume else 0f
                    for (index in 0 until count) {
                        gate += (targetGain - gate) * 0.014f
                        audio[index] *= gate
                    }
                    player.write(audio, count)

                    if (frameIndex++ % 4 == 0) {
                        onFrame(RadioFrame(center, rate, fft.measure(i, q), processor.levelDb, isOpen))
                    }
                }
            }
        } catch (error: Exception) {
            if (!closed) onError(source.explain(error) ?: readableError(error))
        } finally {
            runCatching { source.close() }
        }
    }

    private fun readableError(error: Exception): String = when (error) {
        is UnknownHostException -> "Endereço do servidor não encontrado."
        is SocketTimeoutException -> "O servidor não respondeu a tempo ou parou de enviar IQ."
        is ConnectException -> "Conexão recusada. Confira o servidor e a porta."
        is EOFException -> "O servidor encerrou a transmissão IQ."
        else -> error.localizedMessage ?: "A sessão de recepção foi interrompida."
    }
}

private class PcmPlayer(bufferMs: Int) : Closeable {
    private val track: AudioTrack

    init {
        val minimum = AudioTrack.getMinBufferSize(
            AUDIO_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT
        )
        check(minimum > 0) { "Saída de áudio de 48 kHz indisponível." }
        track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            )
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(AUDIO_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT).build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(minimum * 2, AUDIO_RATE / 1_000 * bufferMs * Float.SIZE_BYTES))
            .build()
        try {
            check(track.state == AudioTrack.STATE_INITIALIZED) { "A saída de áudio não inicializou." }
            track.play()
        } catch (error: Exception) {
            track.release()
            throw error
        }
    }

    fun write(samples: FloatArray, count: Int) {
        if (count == 0) return
        val written = track.write(samples, 0, count, AudioTrack.WRITE_BLOCKING)
        check(written >= 0) { "A saída de áudio foi interrompida." }
    }

    override fun close() {
        try {
            track.pause()
            track.flush()
        } finally {
            track.release()
        }
    }
}

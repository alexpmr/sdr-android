package io.github.alexpmr.sdrandroid

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import java.io.Closeable
import java.io.IOException

/** Microfone do aparelho ou a entrada de áudio que o Android tiver selecionado. Exige a permissão já concedida. */
internal class MicrophoneInput : AudioInput {
    private val recorder = createRecorder()
    private var pcm = ShortArray(0)
    override val rate = recorder.sampleRate

    init {
        try {
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "O microfone não iniciou." }
        } catch (error: Exception) {
            recorder.release()
            throw error
        }
    }

    override fun read(samples: FloatArray): Int {
        if (pcm.size != samples.size) pcm = ShortArray(samples.size)
        while (true) {
            val count = recorder.read(pcm, 0, pcm.size, AudioRecord.READ_NON_BLOCKING)
            if (count < 0) throw IOException("O Android interrompeu a captura do microfone ($count).")
            if (count > 0) {
                for (index in 0 until count) samples[index] = pcm[index] / 32768f
                return count
            }
            Thread.sleep(8)
        }
    }

    override fun close() {
        runCatching { recorder.stop() }
        recorder.release()
    }

    @SuppressLint("MissingPermission")
    private fun createRecorder(): AudioRecord {
        for (rate in listOf(AUDIO_RATE, 44_100)) {
            val minimum = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minimum <= 0) continue
            val recorder = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                .setBufferSizeInBytes(maxOf(minimum * 2, rate / 5))
                .build()
            if (recorder.state == AudioRecord.STATE_INITIALIZED) return recorder
            recorder.release()
        }
        throw IOException("O Android não disponibilizou o microfone.")
    }
}

/** Analisa o áudio sem reproduzi-lo, para não realimentar o microfone pelo alto-falante. */
internal class AudioEngine(
    private val openInput: () -> AudioInput,
    private val onConnected: () -> Unit,
    private val onFrame: (RadioFrame, Boolean) -> Unit,
    private val onError: (String) -> Unit,
    private val onAudio: (FloatArray, Int, Int) -> Unit
) : Closeable {
    @Volatile private var closed = false
    private val worker = Thread(::run, "PT2VHF-Audio")

    fun start() = worker.start()

    override fun close() {
        closed = true
        worker.interrupt()
    }

    private fun run() {
        try {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
            openInput().use { input ->
                val analyzer = AudioAnalyzer(input.rate)
                val samples = FloatArray(input.rate / 50)
                var connected = false
                while (!closed) {
                    val count = input.read(samples)
                    if (!connected) {
                        connected = true
                        onConnected()
                    }
                    onAudio(samples, count, input.rate)
                    analyzer.accept(samples, count) { onFrame(it, analyzer.muted) }
                }
            }
        } catch (error: Exception) {
            if (!closed) onError(error.localizedMessage ?: "A captura do microfone foi interrompida.")
        }
    }
}

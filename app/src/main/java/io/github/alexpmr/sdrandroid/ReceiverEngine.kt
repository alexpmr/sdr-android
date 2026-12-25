package io.github.alexpmr.sdrandroid

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import android.os.SystemClock
import java.io.Closeable
import java.io.EOFException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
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
    val rate = source.rate
    /** Silencia a saída durante a varredura. */
    @Volatile var muted = false
    @Volatile var audioOptions = AudioOptions()
    @Volatile var recording: Recording? = null
    private val requestedCenter = AtomicLong(0)
    private val modeRequest = AtomicReference<ModeRequest?>()
    @Volatile private var closed = false
    private val worker = Thread(::run, "PT2VHF-IQ")

    /** Recebe outra faixa sem mexer no VFO, que pode ficar fora dela. */
    fun moveCenter(center: Long) = requestedCenter.set(center.coerceIn(MIN_FREQUENCY, MAX_FREQUENCY))

    /** Analisa o sinal sintonizado. Trocar a frequência ou o centro no meio recomeça a captura; um pedido novo substitui o anterior. */
    fun detectMode(onResult: (Long, ModeGuess?) -> Unit) = modeRequest.set(ModeRequest(onResult))

    fun cancelDetection() = modeRequest.set(null)

    private class ModeRequest(val onResult: (Long, ModeGuess?) -> Unit)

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
            val fixed = source.fixedCenter
            var center = fixed ?: captureCenter(frequency)
            source.open(center)

            val sampleCount = rate / 50
            val i = FloatArray(sampleCount)
            val q = FloatArray(sampleCount)
            val audio = FloatArray(AUDIO_RATE / 50)
            val fft = SpectrumFft()
            var processor = ChannelDsp(rate, frequency - center, mode, width)
            val noise = NoiseSquelch()
            var spectrumSize = 1
            var tuned = true
            var gate = 0f
            var volume = current.volume
            var effects = AudioProcessor(audioOptions)
            var quietBlocks = QUIET
            var silent = false
            val silence = FloatArray(AUDIO_RATE / 50)
            var frameIndex = 0
            var analyzed: ModeRequest? = null
            var capture: ModeCapture? = null
            var captured = 0L to 0L
            onConnected()

            PcmPlayer(source.audioBufferMs).use { player ->
                fun receive(next: Long) {
                    center = next
                    source.tune(center)
                    if (muted) source.discardStale(i, q, SystemClock::uptimeMillis) { closed }
                    else {
                        // Silence replaces the dropped IQ so the audio cushion is not consumed.
                        audio.fill(0f)
                        repeat(source.settleBlocks) {
                            source.read(i, q)
                            player.write(audio, audio.size)
                        }
                    }
                    fft.reset()
                    noise.reset()
                    frameIndex = 0
                }
                fun reaches(tuning: Tuning): Boolean {
                    val passband = tuning.passband
                    return abs(tuning.frequency - center) <= rate * 0.46 - maxOf(abs(passband.first), abs(passband.last))
                }
                tuned = fixed == null || reaches(current)
                while (!closed) {
                    current = tuning
                    val moved = requestedCenter.getAndSet(0)
                    if (fixed == null && moved != 0L && moved != center) {
                        receive(moved)
                        tuned = reaches(current)
                        processor = ChannelDsp(rate, frequency - center, mode, width)
                        quietBlocks = QUIET
                    }
                    if (current.frequency != frequency || current.mode != mode || current.width != width) {
                        frequency = current.frequency
                        mode = current.mode
                        width = current.width
                        if (fixed == null && !reaches(current)) receive(captureCenter(frequency))
                        tuned = fixed == null || reaches(current)
                        processor = ChannelDsp(rate, frequency - center, mode, width)
                        quietBlocks = QUIET
                    }
                    source.read(i, q)
                    if (fixed != null) {
                        val next = source.fixedCenter ?: center
                        if (source.takeJump() || next != center) {
                            center = next
                            tuned = reaches(current)
                            processor = ChannelDsp(rate, frequency - center, mode, width)
                            quietBlocks = QUIET
                            fft.reset()
                            noise.reset()
                            frameIndex = 0
                        }
                    }
                    recording?.takeIf { it.iq }?.wav?.write(i, q, i.size, center)
                    val request = modeRequest.get()
                    if (request == null || !tuned || muted) capture = null
                    else {
                        if (capture == null || request !== analyzed || captured != frequency to center) {
                            analyzed = request
                            captured = frequency to center
                            capture = ModeCapture(rate, frequency - center, MODE_SECONDS)
                        }
                        val filled = capture
                        if (filled.add(i, q)) {
                            capture = null
                            modeRequest.compareAndSet(request, null)
                            val (at, middle) = captured
                            Thread({
                                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                                val guess = runCatching {
                                    ModeDetector.detect(filled.i, filled.q, (middle - at).toDouble())
                                }.getOrNull()
                                if (!closed) request.onResult(at, guess)
                            }, "PT2VHF-Modo").start()
                        }
                    }
                    val count = if (tuned) processor.process(i, q, audio) else audio.size.also { audio.fill(0f) }
                    val levelDb = if (tuned) processor.levelDb else -120f
                    onAudio(audio, count, frequency, mode)
                    if (AutoGain.appliesTo(mode)) autoGain.process(audio, count)
                    val options = audioOptions
                    if (!effects.matches(options)) effects = AudioProcessor(options)
                    effects.process(audio, count)
                    val threshold = if (current.autoSquelch) noise.threshold(rate, spectrumSize, width, quietBlocks < QUIET)
                        else current.squelch
                    // A voz em SSB e CW tem pausas, e o canal continua aberto durante elas.
                    val step = if (mode == RadioMode.USB || mode == RadioMode.LSB || mode == RadioMode.CW) 1 else HANG
                    quietBlocks = if (threshold == null || levelDb >= threshold) 0 else minOf(quietBlocks + step, QUIET)
                    val isOpen = tuned && quietBlocks < QUIET
                    val targetGain = if (isOpen && !muted) 1f else 0f
                    for (index in 0 until count) {
                        gate += (targetGain - gate) * 0.014f
                        audio[index] *= gate
                    }
                    // A gravação sai como se ouve, mas não depende do volume.
                    if (!muted) recording?.takeIf { !it.iq }?.wav?.write(audio, null, count)
                    for (index in 0 until count) {
                        volume += (current.volume - volume) * 0.014f
                        audio[index] *= volume
                    }
                    if (muted) silent = true
                    else {
                        // Na varredura o áudio não dita o ritmo; ao voltar, repõe a folga que esvaziou.
                        if (silent) {
                            silent = false
                            repeat(source.audioBufferMs / 20) { player.write(silence, silence.size) }
                        }
                        player.write(audio, count)
                    }

                    fft.accumulate(i, q)
                    if (++frameIndex % 4 == 0) {
                        val spectrum = fft.average()
                        spectrumSize = spectrum.size
                        noise.update(spectrum)
                        onFrame(RadioFrame(center, rate, spectrum, levelDb, isOpen, tuned = tuned))
                    }
                }
            }
        } catch (error: Exception) {
            if (!closed) onError(source.explain(error) ?: readableError(error))
        } finally {
            runCatching { source.close() }
        }
    }

    private companion object {
        /** Blocos de 20 ms abaixo do squelch até silenciar em USB, LSB e CW. Nos demais modos, [HANG] vezes menos. */
        const val QUIET = 40
        const val HANG = 5
        const val MODE_SECONDS = 2.5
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

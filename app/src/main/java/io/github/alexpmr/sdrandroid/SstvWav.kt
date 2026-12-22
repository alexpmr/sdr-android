package io.github.alexpmr.sdrandroid

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream

internal class SstvWav(stream: InputStream) {
    private val input = DataInputStream(stream.buffered())
    val rate: Int
    private val channels: Int
    private var remaining: Long
    private var bytes = ByteArray(0)

    init {
        require(input.readInt() == 0x52494646) { "Selecione um arquivo WAV RIFF." }
        val riffLength = littleUInt32()
        require(riffLength >= 4 && input.readInt() == 0x57415645) { "Arquivo WAV inválido." }
        var available = riffLength - 4
        var format: Format? = null
        var dataSize: Long? = null

        while (available >= 8 && dataSize == null) {
            val chunk = input.readInt()
            val size = littleUInt32()
            available -= 8
            require(size <= available) { "Tamanho de bloco WAV inválido." }
            when (chunk) {
                0x666d7420 -> {
                    require(size >= 16) { "Cabeçalho PCM incompleto." }
                    val codec = littleUInt16()
                    val count = littleUInt16()
                    val sampleRate = littleUInt32()
                    littleUInt32()
                    val align = littleUInt16()
                    val bits = littleUInt16()
                    require(codec == 1 && bits == 16 && count in 1..2 && align == count * 2) {
                        "Use WAV PCM de 16 bits, mono ou estéreo."
                    }
                    require(sampleRate in 8_000L..96_000L) { "Use uma taxa de amostragem entre 8 e 96 kHz." }
                    format = Format(sampleRate.toInt(), count)
                    skipExactly(size - 16)
                }
                0x64617461 -> dataSize = size
                else -> skipExactly(size)
            }
            available -= size
            if (dataSize == null && size % 2 != 0L) {
                require(available > 0) { "Preenchimento WAV ausente." }
                input.readByte()
                available--
            }
        }
        val found = format ?: throw IOException("Formato PCM ausente no WAV.")
        rate = found.rate
        channels = found.channels
        remaining = dataSize ?: throw IOException("Bloco de áudio WAV ausente.")
        require(remaining % (channels * 2) == 0L) { "O WAV termina no meio de uma amostra." }
    }

    fun read(samples: FloatArray): Int {
        val frameSize = channels * 2
        val count = minOf(samples.size.toLong(), remaining / frameSize).toInt()
        if (count == 0) return -1
        val length = count * frameSize
        if (bytes.size < length) bytes = ByteArray(length)
        input.readFully(bytes, 0, length)
        remaining -= length
        for (index in 0 until count) {
            val first = index * frameSize
            val left = pcm16(first)
            samples[index] = if (channels == 1) left / 32768f else (left + pcm16(first + 2)) / 65536f
        }
        return count
    }

    private fun pcm16(offset: Int) = (bytes[offset].toInt() and 255) or (bytes[offset + 1].toInt() shl 8)

    private fun littleUInt16(): Int = input.readUnsignedByte() or (input.readUnsignedByte() shl 8)

    private fun littleUInt32(): Long = Integer.reverseBytes(input.readInt()).toLong() and 0xffffffffL

    private fun skipExactly(length: Long) {
        var left = length
        while (left > 0) {
            val skipped = input.skip(left)
            if (skipped > 0) left -= skipped
            else {
                if (input.read() == -1) throw EOFException("WAV incompleto.")
                left--
            }
        }
    }

    private data class Format(val rate: Int, val channels: Int)
}

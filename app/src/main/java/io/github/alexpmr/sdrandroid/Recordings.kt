package io.github.alexpmr.sdrandroid

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Gravação em andamento. [center] só existe em IQ, que termina se a faixa recebida mudar. */
internal class Recording(val wav: WavRecorder, val center: Long?)

/** Arquivo novo em Download/PT2VHF SDR. O Android 9 só permite sem autorização a pasta do próprio app. */
internal class RecordingFile private constructor(
    val location: String,
    val channel: FileChannel,
    private val publish: () -> Unit
) {
    /** Torna o arquivo visível para os outros apps. */
    fun finish() {
        runCatching(publish)
    }

    companion object {
        private const val FOLDER = "PT2VHF SDR"
        private const val RESERVE = 200_000_000L

        fun name(kind: String, frequency: Long): String =
            "PT2VHF-${kind}_${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())}_${frequency}Hz.wav"

        /** Bytes que cabem numa gravação, com folga para o resto do aparelho. */
        fun room(context: Context): Long =
            (context.getExternalFilesDir(null)?.usableSpace ?: 0) - RESERVE

        fun create(context: Context, name: String): RecordingFile {
            if (Build.VERSION.SDK_INT < 29) {
                val folder = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: throw IOException("Armazenamento indisponível.")
                val file = File(folder, name)
                return RecordingFile(file.path, RandomAccessFile(file, "rw").channel) {}
            }
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "audio/x-wav")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("O Android não criou o arquivo.")
            val file = resolver.openFileDescriptor(uri, "rw") ?: throw IOException("O Android não abriu o arquivo.")
            return RecordingFile(
                "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER/$name",
                ParcelFileDescriptor.AutoCloseOutputStream(file).channel
            ) {
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            }
        }
    }
}

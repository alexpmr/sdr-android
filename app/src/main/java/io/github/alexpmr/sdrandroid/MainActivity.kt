package io.github.alexpmr.sdrandroid

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.WindowInsets
import android.widget.Toast
import android.window.OnBackInvokedDispatcher

class MainActivity : Activity() {
    private var splash: SplashView? = null
    private var receiver: ReceiverScreen? = null
    private var elapsed = 0L
    private var runningSince: Long? = null
    private var imageToSave: Bitmap? = null
    private var driverResult: (() -> Unit)? = null
    private var exitDialog: AlertDialog? = null
    private var resumed = false
    private lateinit var update: PlayUpdate
    private val usbDriver = UsbDriverLauncher(
        this,
        onOpened = { session -> receiver?.usbOpened(session) ?: UsbDriverSource(session).close() },
        onFailed = { reason -> receiver?.usbFailed(reason) }
    )

    private val updateSplash = object : Runnable {
        override fun run() {
            val view = splash ?: return
            if (runningSince == null) {
                runningSince = SystemClock.uptimeMillis()
            }
            val duration = visibleDuration()
            if (duration >= SPLASH_DURATION) {
                elapsed = SPLASH_DURATION
                runningSince = null
                splash = null
                showReceiver()
            } else {
                view.setProgress(duration / SPLASH_DURATION.toFloat())
                view.postOnAnimation(this)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT in 30..34) {
            @Suppress("DEPRECATION")
            window.setDecorFitsSystemWindows(false)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, ::confirmExit)
        }

        update = PlayUpdate(this) { resumed && !isFinishing && receiver?.isBusy() != true }
        usbDriver.restore(savedInstanceState)
        elapsed = savedInstanceState?.getLong(ELAPSED_KEY) ?: 0L
        if (elapsed >= SPLASH_DURATION) {
            showReceiver()
        } else {
            val view = SplashView(this)
            splash = view
            view.setProgress(elapsed / SPLASH_DURATION.toFloat())
            setContentView(view)
        }
    }

    fun confirmExit() {
        if (exitDialog?.isShowing == true || isFinishing) return
        exitDialog = AlertDialog.Builder(this).setTitle("Sair do SDR?")
            .setMessage("A recepção será encerrada e o app será fechado.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Sair") { _, _ -> close() }
            .show()
    }

    /** Encerra a recepção e tira o app dos recentes. Desde o Android 12, o Voltar padrão só o minimiza. */
    private fun close() {
        receiver?.stop()
        receiver?.sstv?.stop()
        finishAndRemoveTask()
    }

    @Deprecated("Até o Android 12L; depois vale o OnBackInvokedDispatcher")
    @Suppress("DEPRECATION")
    override fun onBackPressed() = confirmExit()

    override fun onResume() {
        super.onResume()
        resumed = true
        splash?.postOnAnimation(updateSplash)
        // O Android 15 só concede o foco de áudio ao app que já está em primeiro plano.
        driverResult?.invoke()
        driverResult = null
        receiver?.refreshDefaultSource()
        update.check()
    }

    internal fun updateAnswered(resultCode: Int) = update.handleResult(resultCode)

    internal fun sdrConnected() = usbDriver.sdrConnected()

    internal fun requestUsb(center: Long) = usbDriver.request(center)

    override fun onPause() {
        resumed = false
        splash?.removeCallbacks(updateSplash)
        elapsed = visibleDuration()
        runningSince = null
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong(ELAPSED_KEY, visibleDuration())
        usbDriver.save(outState)
        super.onSaveInstanceState(outState)
    }

    private fun visibleDuration(): Long {
        val started = runningSince ?: return elapsed
        return (elapsed + SystemClock.uptimeMillis() - started).coerceAtMost(SPLASH_DURATION)
    }

    override fun onDestroy() {
        exitDialog?.dismiss()
        super.onDestroy()
    }

    override fun onStop() {
        receiver?.stop()
        receiver?.sstv?.stop()
        super.onStop()
    }

    fun requestSstvMicrophone() = requestMicrophone(SSTV_MIC)

    fun requestSourceMicrophone() = requestMicrophone(SOURCE_MIC)

    private fun requestMicrophone(request: Int) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            microphoneAnswered(request, true)
        } else {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), request)
        }
    }

    private fun microphoneAnswered(request: Int, granted: Boolean) {
        val screen = receiver ?: return
        when (request) {
            SSTV_MIC -> if (granted) screen.sstv.startMicrophone() else screen.sstv.microphoneDenied()
            SOURCE_MIC -> if (granted) screen.analyzeMicrophone() else screen.microphoneDenied()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        microphoneAnswered(requestCode, grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED)
    }

    fun selectSstvWav() = openDocument("audio/*", SSTV_OPEN)

    fun selectIqWav() = openDocument("audio/*", IQ_OPEN)

    /** Cada app dá um tipo diferente ao CSV, por isso o seletor mostra todos os arquivos. */
    fun selectMemoriesCsv() = openDocument("*/*", CSV_OPEN)

    @Suppress("DEPRECATION")
    private fun openDocument(type: String, request: Int) = startActivityForResult(
        Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type), request
    )

    @Suppress("DEPRECATION")
    fun saveMemoriesCsv() = startActivityForResult(
        Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("text/csv").putExtra(Intent.EXTRA_TITLE, "PT2VHF-memorias.csv"),
        CSV_SAVE
    )

    @Suppress("DEPRECATION")
    fun saveSstvImage(image: Bitmap) {
        imageToSave = image
        startActivityForResult(
            Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("image/png").putExtra(Intent.EXTRA_TITLE, "PT2VHF-SSTV-${System.currentTimeMillis()}.png"),
            SSTV_SAVE
        )
    }

    @Deprecated("Activity result bridge for the Android document picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == UsbDriverLauncher.REQUEST) {
            driverResult = { usbDriver.handleResult(resultCode, data) }
            return
        }
        if (requestCode == PlayUpdate.REQUEST) {
            updateAnswered(resultCode)
            return
        }
        val uri = data?.data
        if (requestCode == SSTV_OPEN && resultCode == RESULT_OK && uri != null) receiver?.sstv?.openWav(uri)
        if (requestCode == IQ_OPEN && resultCode == RESULT_OK && uri != null) receiver?.openIq(uri)
        if (requestCode == CSV_OPEN && resultCode == RESULT_OK && uri != null) receiver?.importMemories(uri)
        if (requestCode == CSV_SAVE && resultCode == RESULT_OK && uri != null) receiver?.exportMemories(uri)
        if (requestCode == SSTV_SAVE) {
            val image = imageToSave
            imageToSave = null
            if (resultCode == RESULT_OK && uri != null && image != null) {
                Thread({
                    val saved = runCatching {
                        contentResolver.openOutputStream(uri)?.use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    }.getOrNull() == true
                    runOnUiThread {
                        Toast.makeText(this, if (saved) "Imagem SSTV salva." else "Não foi possível salvar a imagem.", Toast.LENGTH_SHORT).show()
                    }
                }, "PT2VHF-SSTV-PNG").start()
            }
        }
    }

    private fun showReceiver() {
        val screen = ReceiverScreen(this)
        receiver = screen
        setContentView(screen)
    }

    private companion object {
        const val SPLASH_DURATION = 5_000L
        const val ELAPSED_KEY = "splash.elapsed"
        const val SSTV_MIC = 301
        const val SSTV_OPEN = 302
        const val SSTV_SAVE = 303
        const val SOURCE_MIC = 304
        const val IQ_OPEN = 305
        const val CSV_OPEN = 306
        const val CSV_SAVE = 307
    }
}

internal fun View.applySystemBarPadding() {
    if (Build.VERSION.SDK_INT >= 30) {
        setOnApplyWindowInsetsListener { view, insets ->
            val safe = insets.getInsets(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
    }
}

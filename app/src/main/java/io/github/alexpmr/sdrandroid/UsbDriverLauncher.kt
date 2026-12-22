package io.github.alexpmr.sdrandroid

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Bundle
import java.io.IOException

/** Pede a um driver instalado que abra o dongle e devolve a sessão pronta ou o motivo da falha. */
internal class UsbDriverLauncher(
    private val activity: Activity,
    private val onOpened: (UsbSession) -> Unit,
    private val onFailed: (String?) -> Unit
) {
    private var port = 0

    fun request(center: Long) {
        val drivers = installedDrivers()
        when (drivers.size) {
            0 -> offerInstall()
            1 -> launch(drivers.first().second, center)
            else -> AlertDialog.Builder(activity).setTitle("Driver do SDR USB")
                .setItems(drivers.map { it.first }.toTypedArray()) { _, index -> launch(drivers[index].second, center) }
                .setOnCancelListener { onFailed(null) }
                .show()
        }
    }

    fun handleResult(resultCode: Int, data: Intent?) {
        val opened = port
        port = 0
        if (resultCode == Activity.RESULT_OK && opened != 0) {
            onOpened(UsbSession(
                opened,
                data?.getIntArrayExtra("supportedTcpCommands")?.toSet(),
                dongleName(data?.getStringExtra("deviceName"))
            ))
        } else {
            val code = data?.takeIf { it.hasExtra(ERROR_CODE) }?.getIntExtra(ERROR_CODE, 0)
            onFailed(driverFailure(code, data?.getStringExtra("detailed_exception_message")))
        }
    }

    fun save(state: Bundle) = state.putInt(PORT_KEY, port)

    fun restore(state: Bundle?) {
        port = state?.getInt(PORT_KEY) ?: 0
    }

    /**
     * Há um SDR ligado ao cabo OTG. Vários dongles usam identificadores de outras marcas; com o driver
     * instalado, basta uma interface própria do fabricante, que teclados, mouses e pendrives não têm.
     */
    fun sdrConnected(): Boolean {
        val devices = activity.getSystemService(UsbManager::class.java)?.deviceList?.values.orEmpty()
        if (devices.any { it.vendorId == REALTEK && it.productId in RTL2832U }) return true
        return devices.any { device ->
            (0 until device.interfaceCount).any { device.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC }
        } && installedDrivers().isNotEmpty()
    }

    private fun installedDrivers(): List<Pair<String, ComponentName>> {
        val packages = activity.packageManager
        @Suppress("DEPRECATION")
        return packages.queryIntentActivities(
            Intent(Intent.ACTION_VIEW, Uri.parse("iqsrc://")), PackageManager.MATCH_DEFAULT_ONLY
        ).map { it.loadLabel(packages).toString() to ComponentName(it.activityInfo.packageName, it.activityInfo.name) }
    }

    @Suppress("DEPRECATION")
    private fun launch(driver: ComponentName, center: Long) {
        try {
            port = freeLoopbackPort()
            activity.startActivityForResult(
                Intent(Intent.ACTION_VIEW, Uri.parse(driverUri(port, center))).setComponent(driver), REQUEST
            )
        } catch (_: ActivityNotFoundException) {
            fail("O driver RTL-SDR não está mais instalado.")
        } catch (_: SecurityException) {
            fail("O Android não permitiu abrir o driver RTL-SDR.")
        } catch (_: IOException) {
            fail("Não foi possível reservar uma porta local para o driver RTL-SDR.")
        }
    }

    private fun fail(reason: String) {
        port = 0
        onFailed(reason)
    }

    private fun offerInstall() {
        onFailed("Instale o SDR driver para usar o RTL-SDR no USB.")
        AlertDialog.Builder(activity).setTitle("Driver RTL-SDR")
            .setMessage(
                "Para acessar o dongle pelo cabo OTG, o app usa o SDR driver, da Signalware, " +
                    "gratuito no Google Play. Depois de instalar, volte aqui e toque em Ligar."
            )
            .setNegativeButton("Agora não", null)
            .setPositiveButton("Abrir Google Play") { _, _ -> openStore() }
            .show()
    }

    private fun openStore() {
        for (address in listOf("market://details?id=", "https://play.google.com/store/apps/details?id=")) {
            if (activity.openLink(address + DRIVER_PACKAGE)) return
        }
        onFailed("Procure por “SDR driver” da Signalware na loja de apps.")
    }

    /** O driver informa o caminho USB; o Android informa o nome gravado no dongle, como "Blog V4L". */
    private fun dongleName(driverName: String?): String? {
        if (driverName == null) return null
        val devices = activity.getSystemService(UsbManager::class.java)?.deviceList?.values.orEmpty()
        val device = devices.firstOrNull { driverName.endsWith(it.deviceName) } ?: return null
        return listOfNotNull(device.manufacturerName, device.productName).joinToString(" ").trim()
            .takeIf(String::isNotEmpty)
    }

    companion object {
        const val REQUEST = 401
        private const val REALTEK = 0x0bda
        private val RTL2832U = setOf(0x2832, 0x2838)
        private const val PORT_KEY = "usb.port"
        private const val ERROR_CODE = "detailed_exception_code"
    }
}

internal fun Activity.openLink(address: String): Boolean = try {
    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address)))
    true
} catch (_: ActivityNotFoundException) {
    false
}

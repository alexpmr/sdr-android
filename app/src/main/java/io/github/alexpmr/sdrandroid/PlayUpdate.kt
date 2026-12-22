package io.github.alexpmr.sdrandroid

import android.app.Activity
import android.content.Context
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.UpdateAvailability

/**
 * Oferece a versão nova do Google Play ao abrir o app, na tela do próprio Play.
 * Sem rede, sem o Play ou com o app instalado por APK, a consulta falha e nada aparece.
 */
internal class PlayUpdate(private val activity: Activity, private val canInterrupt: () -> Boolean) {
    private val manager = createManager(activity.applicationContext)
    private var answered = false
    private var declined = false

    /** Chamado a cada retorno ao app: também retoma uma atualização que ficou pela metade. */
    fun check() {
        if (declined) return
        manager.appUpdateInfo.addOnSuccessListener(::offer)
    }

    fun handleResult(resultCode: Int) {
        // Quem recusa só volta a ser perguntado na próxima abertura.
        if (resultCode != Activity.RESULT_OK) declined = true
    }

    private fun offer(info: AppUpdateInfo) {
        if (declined || !canInterrupt()) return
        val pending = when (info.updateAvailability()) {
            UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS -> true
            UpdateAvailability.UPDATE_AVAILABLE -> !answered && info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)
            else -> false
        }
        answered = true
        if (!pending) return
        runCatching {
            manager.startUpdateFlowForResult(
                info, activity, AppUpdateOptions.defaultOptions(AppUpdateType.IMMEDIATE), REQUEST
            )
        }
    }

    companion object {
        const val REQUEST = 305
        var createManager: (Context) -> AppUpdateManager = AppUpdateManagerFactory::create
    }
}

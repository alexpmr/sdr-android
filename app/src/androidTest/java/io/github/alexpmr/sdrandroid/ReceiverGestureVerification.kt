package io.github.alexpmr.sdrandroid

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.ActivityManager
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import com.google.android.play.core.appupdate.testing.FakeAppUpdateManager
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class ReceiverGestureVerification : Instrumentation() {
    private val notes = mutableListOf<String>()
    private lateinit var activity: Activity
    private var downTime = 0L
    private var scenario = ""
    private var sstvPort: Int? = null

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        scenario = arguments?.getString("scenario").orEmpty()
        sstvPort = arguments?.getString("sstvPort")?.toIntOrNull()
        start()
    }

    override fun onStart() {
        val results = Bundle()
        val success = runCatching {
            if (scenario == "update") {
                verifyUpdate()
                return@runCatching
            }
            activity = open()
            if (scenario == "receiver") verifySplash()
            verifyLauncherName()
            when (scenario) {
                "mic" -> verifyMicrophone()
                "tuner" -> verifyTuner()
                "tools" -> verifyTools()
                "sstv" -> verifySstv()
                "usb" -> verifyUsb()
                else -> verifyReceiver()
            }
        }
        success.exceptionOrNull()?.let { notes.add(it.stackTraceToString()) }
        results.putString("stream", "\n" + notes.joinToString("\n") + "\n")
        finish(if (success.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, results)
    }

    private fun open(): Activity = startActivitySync(
        Intent().setClassName(targetContext.packageName, MainActivity::class.java.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )

    private fun verifySplash() {
        val version = targetContext.packageManager.getPackageInfo(targetContext.packageName, 0).versionName
        val date = targetContext.getString(R.string.version_date)
        check(Regex("\\d{2}/\\d{2}/20\\d{2}").matches(date)) { "Data da versão: $date" }
        awaitNode { it.description == "PT2VHF SDR Tool v$version ($date)" }
        SystemClock.sleep(1_000)
        screenshot("splash")
        notes.add("OK | splash | versão $version ($date)")
    }

    private fun verifyLauncherName() {
        val packages = targetContext.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(targetContext.packageName)
        @Suppress("DEPRECATION")
        val name = checkNotNull(packages.resolveActivity(launcher, 0)).loadLabel(packages).toString()
        val app = targetContext.applicationInfo.loadLabel(packages).toString()
        check(name == "SDR" && app == "SDR") { "Nome no aparelho: $name / $app" }
        awaitText("PT2VHF SDR Tool")
        notes.add("OK | nome | SDR embaixo do ícone e PT2VHF SDR Tool dentro do app")
    }

    private fun verifyTuner() {
        chooseSource("Simulador")
        tap(awaitText("Ligar"))
        awaitText("RECEBENDO")
        awaitText("Filtro 14 kHz")
        awaitText("Passo 5 kHz")

        press("FM")
        awaitFrequency { it == 98_100_000L }
        awaitText("Filtro 180 kHz")
        awaitText("Passo 100 kHz")
        awaitLevel { it > -30 }
        tap(awaitNode { it.description == "Aumentar frequência" })
        awaitFrequency { it == 98_200_000L }
        press("2 m")
        awaitFrequency { it == 145_430_000L }
        awaitText("Filtro 14 kHz")
        press("FM")
        awaitFrequency { it == 98_200_000L }
        press("FM")
        awaitFrequency { it == 98_100_000L }
        SystemClock.sleep(3_000)
        screenshot("bandas")
        press("40 m")
        awaitFrequency { it == 7_100_000L }
        awaitText("Filtro 2,72 kHz")
        press("Aviação")
        awaitFrequency { it == 121_500_000L }
        repeat(3) { tap(awaitNode { it.description == "Aumentar frequência" }) }
        awaitFrequency { it == 121_525_000L }
        press("2 m")
        awaitFrequency { it == 145_430_000L }
        notes.add("OK | bandas | FM, 40 m, aviação e 2 m com modo, filtro e passo próprios, e a última frequência de cada uma")

        press("433 MHz")
        awaitFrequency { it == 433_920_000L }
        awaitText("Filtro 14 kHz")
        press("915 MHz")
        awaitFrequency { it == 915_000_000L }
        awaitText("Passo 12,5 kHz")
        selectFrequency("14,2")
        check(isSelected("USB") && isSelected("20 m"))
        selectFrequency("3,7")
        check(isSelected("LSB") && isSelected("80 m"))
        press("2 m")
        awaitFrequency { it == 145_430_000L }
        check(isSelected("NFM"))
        notes.add("OK | 433 e 915 MHz, e HF | bandas novas, USB em 20 m, LSB em 80 m e NFM de volta em 2 m")

        tap(awaitText("SQL  aberto"))
        clickDialog("Automático")
        awaitText("SQL  auto")
        awaitNode { it.text.startsWith("Nível RF") && !it.text.endsWith("silenciado") }
        selectFrequency("146,97")
        awaitNode { it.text.startsWith("Nível RF") && it.text.endsWith("silenciado") }
        selectFrequency("145,43")
        awaitNode { it.text.startsWith("Nível RF") && !it.text.endsWith("silenciado") }
        notes.add("OK | squelch automático | aberto no sinal e fechado no ruído")

        press("USB")
        tap(awaitText("Filtro 2,72 kHz"))
        clickDialog("1,8 kHz")
        awaitText("Filtro 1,8 kHz")
        press("RAW")
        awaitText("Filtro 24 kHz")
        press("DSB")
        awaitText("Filtro 6 kHz")
        awaitText("RECEBENDO")
        press("USB")
        awaitText("Filtro 1,8 kHz")
        notes.add("OK | modos e filtro | RAW, DSB e largura de USB lembrada ao trocar de modo")

        tap(awaitText("Passo 100 Hz"))
        clickDialog("1 kHz")
        tap(awaitNode { it.description == "Aumentar frequência" })
        awaitFrequency { it == 145_431_000L }
        notes.add("OK | passo | escolha de 1 kHz aplicada ao botão +")

        tap(awaitText("VFO A"))
        awaitText("VFO B")
        awaitFrequency { it == 146_520_000L }
        awaitText("Filtro 14 kHz")
        tap(awaitText("VFO B"))
        awaitText("VFO A")
        awaitFrequency { it == 145_431_000L }
        awaitText("Filtro 1,8 kHz")
        notes.add("OK | VFO A e B | frequência, modo e filtro próprios")

        tap(awaitText("Memórias"))
        dialogNodes { it.text?.startsWith("APRS Brasil") == true }
        screenshot("memorias")
        clickDialog("APRS Brasil\n145,5700 MHz  ·  NFM")
        awaitFrequency { it == 145_570_000L }
        tap(awaitText("Memórias"))
        clickDialog("FRS  ›\n22 canais prontos")
        dialogNodes { it.text?.startsWith("FRS 1\n") == true }
        screenshot("frs")
        clickDialog("FRS 1\n462,5625 MHz  ·  NFM")
        awaitFrequency { it == 462_562_500L }
        awaitText("Filtro 11 kHz")
        notes.add("OK | FRS | 22 canais na lista e canal 1 sintonizado")
        selectFrequency("146,970")
        tap(awaitText("Memórias"))
        pressDialog("Salvar atual")
        setDialogField(0, "Repetidora; teste")
        clickDialog("Salvar")
        runOnMainSync { activity.finish() }
        waitForIdleSync()
        activity = open()
        awaitFrequency { it == 146_970_000L }
        awaitText("Passo 1 kHz")
        tap(awaitText("Memórias"))
        pressDialog("Excluir")
        dialogNodes { it.text?.toString() == "Excluir memórias" }
        pressDialog("Repetidora; teste  ·  146,9700")
        clickDialog("Excluir")
        tap(awaitText("Memórias"))
        dialogNodes { it.text?.startsWith("APRS Brasil") == true }
        check(uiAutomation.rootInActiveWindow.findAccessibilityNodeInfosByText("Repetidora").isEmpty())
        clickDialog("Fechar")
        notes.add("OK | memórias | sintonizar, salvar, manter ao reabrir e excluir")
    }

    private fun verifyTools() {
        chooseSource("Simulador")
        tap(awaitText("Ligar"))
        awaitText("RECEBENDO")

        press("RAW")
        press("AUTO")
        awaitNode { it.text == "AUTO · NFM" }
        for ((frequency, mode) in listOf("145,65" to "AM", "145,8" to "CW", "98,1" to "WFM")) {
            selectFrequency(frequency)
            awaitNode { it.text == "AUTO · $mode" }
            awaitNode { it.text.startsWith("Auto: $mode") }
        }
        selectFrequency("145,43")
        awaitNode { it.text == "AUTO · NFM" }
        awaitNode { it.text.startsWith("Auto: NFM") }
        awaitFrequency { it == 145_430_000L }
        screenshot("modo-auto")
        press("NFM")
        awaitNode { it.text == "AUTO" }
        check(isSelected("NFM"))
        selectFrequency("145,65")
        SystemClock.sleep(5_000)
        check(isSelected("NFM")) { "O modo mudou com o Auto desligado." }
        selectFrequency("145,43")
        notes.add("OK | modo Auto | NFM, AM, CW e WFM detectados, sem sair do canal, e desligado ao escolher um modo")

        tap(awaitText("Ruído"))
        clickDialog("Forte")
        awaitText("Ruído forte")
        tap(awaitText("Notch"))
        setDialogField(0, "20")
        pressDialog("Aplicar")
        dialogNodes { it.text?.toString() == "Tom a remover, em Hz" }
        setDialogField(0, "720")
        clickDialog("Aplicar")
        awaitText("Notch 720 Hz")
        tap(awaitText("Equalizador"))
        clickDialog("Voz clara")
        awaitText("Voz clara")
        awaitLevel { it > -30 }
        SystemClock.sleep(700)
        screenshot("audio")
        notes.add("OK | áudio | ruído forte, notch em 720 Hz, tom inválido recusado e equalizador, com a recepção ativa")

        val audio = record("Áudio") { it.startsWith("PT2VHF-Audio_") }
        targetContext.contentResolver.openInputStream(audio.first)!!.use {
            val wav = SstvWav(it)
            val samples = FloatArray(AUDIO_RATE * 2)
            check(wav.rate == AUDIO_RATE && wav.read(samples) == samples.size) { "Gravação de áudio curta" }
            check(samples.any { value -> abs(value) > 0.01f }) { "Gravação de áudio muda" }
        }
        notes.add("OK | gravação de áudio | ${audio.second}, com som")
        val iq = record("IQ") { it.startsWith("PT2VHF-IQ_") && it.endsWith("_145415000Hz.wav") }
        tap(awaitText("Desligar"))
        awaitText("DESLIGADO")

        val screen = checkNotNull(find<ReceiverScreen>(activity.window.decorView))
        selectFrequency("98,1")
        runOnMainSync { screen.openIq(iq.first, iq.second) }
        awaitText("Arquivo IQ  ▾")
        tap(awaitText("Ligar"))
        awaitText("RECEBENDO")
        awaitFrequency { it == 145_430_000L }
        press("NFM")
        awaitLevel { it > -30 }
        val range = awaitRange()
        check(abs(range.center - 145_415_000) <= 1_000 && abs(range.width - 240_000) <= 2_000)
        selectFrequency("146,97")
        awaitNode { it.text.startsWith("VFO fora da gravação") }
        tap(awaitNode { it.text.startsWith("Zoom ") })
        awaitFrequency { it == 145_430_000L }
        tap(awaitText("Scanner"))
        awaitNode { it.text.endsWith("sinais nesta janela") }
        screenshot("arquivo-iq")
        tap(awaitText("Parar scanner"))
        val clock = Regex("""\d\d/\d\d/\d{4} \d\d:\d\d:\d\d  ·  0:00:0\d / 0:00:0\d""")
        awaitNode { clock.matches(it.text) }
        press("Pausar")
        awaitText("▶ Continuar")
        SystemClock.sleep(400)
        val held = awaitNode { clock.matches(it.text) }.text
        SystemClock.sleep(1_300)
        check(awaitNode { clock.matches(it.text) }.text == held) { "A reprodução não parou" }
        press("−10 s")
        awaitNode { clock.matches(it.text) && "·  0:00:00 /" in it.text }
        screenshot("linha-do-tempo")
        press("▶ Continuar")
        awaitText("Pausar")
        awaitNode { clock.matches(it.text) && "·  0:00:01 /" in it.text }
        awaitLevel { it > -30 }
        notes.add("OK | linha do tempo | horário original, pausa, salto e continuação da gravação IQ")
        tap(awaitText("Desligar"))
        notes.add("OK | gravação de IQ | ${iq.second} reaberta no próprio app, com o sinal, o centro e a lista de sinais")

        val packets = File(targetContext.cacheDir, "aprs_145555000Hz.wav")
        writePackets(packets)
        runOnMainSync { screen.openIq(Uri.fromFile(packets), packets.name) }
        awaitText("Arquivo IQ  ▾")
        tap(awaitText("Decodificar"))
        tap(awaitStill { it.text == "APRS 145,570" }) // Abrir o painel rola a tela.
        awaitFrequency { it == 145_570_000L }
        tap(awaitText("Ligar"))
        awaitNode { it.text == "CTCSS  ·  100,0 Hz" }
        awaitNode { it.text.startsWith("DTMF  ·  ") && it.text.contains("159#") }
        awaitNode { it.text.contains("PT2VHF-9") && it.text.contains("15,7917° S 47,8817° O") && it.text.contains("67 km/h, 88°") }
        SystemClock.sleep(700)
        screenshot("decodificadores")
        tap(awaitStill { it.text == "Limpar" })
        tap(awaitText("Desligar"))
        awaitText("DESLIGADO")
        tap(awaitStill { it.text == "Decodificar" })
        SystemClock.sleep(1_000)
        notes.add("OK | decodificadores | APRS com posição, DTMF e CTCSS de um arquivo IQ em NFM")

        val picture = File(targetContext.cacheDir, "sstv_145555000Hz.wav")
        writeNfm(picture, robot36(lines = 60), tone = 0.0)
        runOnMainSync { screen.openIq(Uri.fromFile(picture), picture.name) }
        awaitStill { it.text == "Arquivo IQ  ▾" }
        tap(awaitStill { it.text == "SSTV RX" })
        awaitShown { it.text == "Áudio SDR · 145,5700 MHz NFM · aguardando uma imagem…" }
        check(isSelected("SSTV RX"))
        awaitShown { it.description == "Imagem recebida por SSTV" }
        awaitShown { Regex("Áudio SDR · Robot 36 · 5\\d/240 linhas").matches(it.text) }
        screenshot("sstv")
        tap(awaitText("Desligar"))
        awaitText("DESLIGADO")
        tap(awaitStill { it.text == "SSTV RX" })
        SystemClock.sleep(1_000)
        notes.add("OK | SSTV | um toque liga a recepção, mostra o painel e monta a imagem de um arquivo IQ em NFM")

        val csv = File(targetContext.cacheDir, "memorias.csv")
        csv.writeText("Location,Name,Frequency,Mode\n0,Repetidora CHIRP,146.970000,FM\n1,Repetidora CHIRP,146.970000,FM\n")
        runOnMainSync { screen.importMemories(Uri.fromFile(csv)) }
        awaitText("1 memória importada.")
        runOnMainSync { screen.importMemories(Uri.fromFile(csv)) }
        awaitText("Todos os canais do arquivo já estavam nas memórias.")
        runOnMainSync { screen.exportMemories(Uri.fromFile(csv)) }
        awaitText("Memórias exportadas.")
        check(MemoryCsv.read(csv.readText()).size == DEFAULT_MEMORIES.size + 1)
        csv.writeText("nada")
        runOnMainSync { screen.importMemories(Uri.fromFile(csv)) }
        awaitNode { it.text.startsWith("Este arquivo não é um CSV do CHIRP") }
        tap(awaitText("Memórias"))
        dialogNodes { it.text?.startsWith("Repetidora CHIRP") == true }
        clickDialog("CSV do CHIRP  ›\nImportar ou exportar")
        dialogNodes { it.text?.toString() == "Exportar\n${DEFAULT_MEMORIES.size + 1} memórias" }
        screenshot("chirp")
        clickDialog("Cancelar")
        notes.add("OK | CSV do CHIRP | importar sem repetir, exportar e recusar outro arquivo")
    }

    /** Grava cerca de 3 s e devolve o endereço e o nome do arquivo. */
    private fun record(kind: String, matches: (String) -> Boolean): Pair<Uri, String> {
        tap(awaitText("Gravar"))
        dialogNodes { it.text?.toString() == "O que gravar?" }
        val option = dialogNodes { it.text?.startsWith("$kind") == true && it.text.contains("MB por minuto") }.first()
        clickDialog(option.text.toString())
        awaitNode { it.text == "■ 0:03" }
        tap(awaitNode { it.description == "Parar a gravação" })
        val saved = awaitNode { it.text.startsWith("Gravação salva em ") }.text.removePrefix("Gravação salva em ")
        awaitText("Gravar")
        val name = saved.substringAfterLast('/')
        check(matches(name)) { "Nome inesperado: $saved" }
        if (Build.VERSION.SDK_INT < 29) return Uri.fromFile(File(saved)) to name
        val files = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val id = targetContext.contentResolver.query(
            files, arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.IS_PENDING} = 0", arrayOf(name), null
        )!!.use {
            check(it.moveToFirst()) { "$name não apareceu nos downloads" }
            it.getLong(0)
        }
        return Uri.withAppendedPath(files, id.toString()) to name
    }

    /** IQ de um transmissor em NFM com subtom, um pacote APRS e quatro teclas DTMF. */
    private fun writePackets(file: File) {
        val frame = Ax25Frame("PT2VHF-9", "APRS", listOf("WIDE1-1"), "!1547.50S/04752.90W>088/036Teste do app")
        var audio = FloatArray(AUDIO_RATE / 2) + afskAudio(frame).map { it * 0.7f } + FloatArray(AUDIO_RATE / 4)
        for (key in "159#") {
            val row = DTMF_KEYS.indexOfFirst { key in it }
            val high = DTMF_HIGH[DTMF_KEYS[row].indexOf(key)]
            audio = audio + FloatArray(AUDIO_RATE / 5) {
                val turn = 2 * PI * it / AUDIO_RATE
                (0.3 * sin(turn * DTMF_LOW[row]) + 0.3 * sin(turn * high)).toFloat()
            } + FloatArray(AUDIO_RATE / 10)
        }
        writeNfm(file, audio + FloatArray(AUDIO_RATE), tone = 0.1)
    }

    /** Barras verticais em Robot 36, com o cabeçalho VIS. */
    private fun robot36(lines: Int): FloatArray {
        val samples = ArrayList<Float>()
        var phase = 0.0
        var end = 0.0
        fun tone(hz: Int, ms: Double) {
            end += ms * AUDIO_RATE / 1_000
            while (samples.size < end) {
                samples.add((0.7 * sin(phase)).toFloat())
                phase += 2 * PI * hz / AUDIO_RATE
            }
        }
        tone(1_900, 300.0); tone(1_200, 10.0); tone(1_900, 300.0); tone(1_200, 30.0)
        val code = 8 or 0x80 // Robot 36 com a paridade par.
        for (bit in 0..7) tone(if (code shr bit and 1 == 1) 1_100 else 1_300, 30.0)
        tone(1_200, 30.0)
        for (line in 0 until lines) {
            tone(1_200, 9.0); tone(1_500, 3.0)
            for (bar in 0..7) tone(1_600 + 90 * bar, 11.0)
            tone(if (line % 2 == 0) 1_500 else 2_300, 4.5); tone(1_900, 1.5)
            for (bar in 0..7) tone(if ((bar + line) % 2 == 0) 1_700 else 2_100, 5.5)
        }
        return samples.toFloatArray() + FloatArray(AUDIO_RATE)
    }

    private fun writeNfm(file: File, audio: FloatArray, tone: Double) {
        val rate = 240_000
        val recorder = WavRecorder(RandomAccessFile(file, "rw").channel, rate, 2) {}
        var phase = 0.0
        val i = FloatArray(4_800)
        val q = FloatArray(4_800)
        for (block in 0 until audio.size * 5 / i.size) {
            for (index in i.indices) {
                val sample = block * i.size + index
                val subtone = tone * sin(2 * PI * 100 * sample / rate)
                phase += 2 * PI * (15_000 + 3_000 * (audio[sample / 5] + subtone)) / rate
                i[index] = (0.3 * cos(phase)).toFloat()
                q[index] = (0.3 * sin(phase)).toFloat()
            }
            recorder.write(i, q, i.size, 145_555_000)
            SystemClock.sleep(3)
        }
        recorder.close()
        recorder.join(20_000)
    }

    /** Aciona um botão mesmo que esteja fora da parte visível de uma lista horizontal. */
    private fun press(text: String) {
        var pressed = false
        runOnMainSync {
            fun visit(view: View): Boolean = when {
                !view.isShown -> false
                view is TextView && view.text.toString() == text -> view.performClick()
                view is ViewGroup -> (0 until view.childCount).any { visit(view.getChildAt(it)) }
                else -> false
            }
            pressed = visit(activity.window.decorView)
        }
        check(pressed) { "Botão $text não encontrado" }
    }

    private fun pressDialog(text: String) {
        val node = dialogNodes { it.text?.toString()?.equals(text, ignoreCase = true) == true }.first()
        fun click(target: AccessibilityNodeInfo?): Boolean =
            target != null && (target.isClickable && target.performAction(AccessibilityNodeInfo.ACTION_CLICK) || click(target.parent))
        check(click(node)) { "Não foi possível selecionar $text." }
    }

    private fun verifyUpdate() {
        val play = FakeAppUpdateManager(targetContext)
        PlayUpdate.createManager = { play }
        activity = open()
        awaitText("Ligar")
        check(!play.isImmediateFlowVisible) { "Atualização oferecida sem versão nova" }
        notes.add("OK | sem versão nova | o app abre normalmente")

        play.setUpdateAvailable(Int.MAX_VALUE)
        chooseSource("Simulador")
        tap(awaitText("Ligar"))
        awaitText("RECEBENDO")
        returnToApp()
        check(!play.isImmediateFlowVisible) { "A atualização interrompeu a recepção" }
        notes.add("OK | durante a recepção | nenhuma interrupção")
        runOnMainSync { activity.finish() }
        waitForIdleSync()

        activity = open()
        awaitUpdateFlow(play)
        notes.add("OK | versão nova no Google Play | oferecida ao abrir o app")
        play.userRejectsUpdate()
        runOnMainSync { (activity as MainActivity).updateAnswered(Activity.RESULT_CANCELED) }
        returnToApp()
        check(!play.isImmediateFlowVisible) { "Insistiu depois da recusa" }
        awaitText("Ligar")
        runOnMainSync { activity.finish() }
        waitForIdleSync()
        activity = open()
        awaitUpdateFlow(play)
        notes.add("OK | recusar a atualização | o app segue e só pergunta na próxima abertura")
    }

    private fun returnToApp() {
        runOnMainSync {
            callActivityOnPause(activity)
            callActivityOnResume(activity)
        }
        SystemClock.sleep(1_000)
    }

    private fun awaitUpdateFlow(play: FakeAppUpdateManager) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (!play.isImmediateFlowVisible) {
            check(SystemClock.uptimeMillis() < deadline) { "A atualização não foi oferecida" }
            SystemClock.sleep(100)
        }
    }

    private fun chooseSource(name: String) {
        tap(awaitNode { it.text.endsWith("▾") })
        clickDialog(name)
    }

    private fun verifyMicrophone() {
        awaitText("Microfone  ▾")
        notes.add("OK | fonte padrão | microfone, sem SDR nem rtl_tcp")

        tap(awaitText("Ligar"))
        uiAutomation.serviceInfo = uiAutomation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        val deny = dialogNodes { it.viewIdResourceName?.endsWith(":id/permission_deny_button") == true }.first()
        check(deny.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        awaitDialogGone()
        awaitNode { it.text.startsWith("Sem a permissão do microfone") }
        awaitText("DESLIGADO")
        notes.add("OK | permissão negada | orientação na tela e receptor desligado")

        uiAutomation.grantRuntimePermission(targetContext.packageName, Manifest.permission.RECORD_AUDIO)
        tap(awaitText("Ligar"))
        awaitText("ANALISANDO")
        awaitNode { it.text.startsWith("Áudio  ·  -") }
        tap(awaitText("Desligar"))
        awaitText("DESLIGADO")
        notes.add("OK | AudioRecord | o microfone do aparelho entregou quadros de espectro")

        val screen = checkNotNull(find<ReceiverScreen>(activity.window.decorView))
        screen.openAudioInput = { ToneInput(1_500 to 0.2, 4_000 to 0.05) }
        tap(awaitText("Ligar"))
        awaitNode { it.text.endsWith("pico 1.500 Hz") }
        val plot = awaitNode { it.description.endsWith("Faixa visível de 0 a 24.000 Hz.") }
        check(snapshotNow().none { it.text in listOf("NFM", "2 m", "VFO A", "Memórias", "Volume", "Sinais do simulador") || it.text.startsWith("SQL") })
        notes.add("OK | espectro de áudio | 0 a 24.000 Hz, pico em 1.500 Hz, controles de rádio ocultos")

        tapAt(plot.bounds.centerX().toFloat(), plot.bounds.centerY().toFloat())
        val marked = awaitNode {
            it.description.startsWith("Ajustar frequência.") && abs(audioHz(it.text) - 12_000) <= 150
        }
        tap(awaitText("Ir ao pico"))
        awaitNode { it.description.startsWith("Ajustar frequência.") && abs(audioHz(it.text) - 1_500) <= 5 }
        tap(awaitText("Scanner"))
        awaitText("2 sinais nesta janela")
        SystemClock.sleep(4_000)
        screenshot("microfone")
        tap(awaitNode { it.text.endsWith("dBFS") && abs(audioHz(it.text) - 4_000) <= 5 })
        awaitNode { it.description.startsWith("Ajustar frequência.") && abs(audioHz(it.text) - 4_000) <= 5 }
        tap(awaitFrequencyControl())
        setDialogField(0, "1000")
        clickDialog("Marcar")
        awaitText("1.000 Hz")
        notes.add("OK | marcador | toque em ${marked.text}, ir ao pico, scanner e entrada em Hz")

        tap(awaitText("SSTV RX"))
        awaitShown { it.text == "Microfone · aguardando uma imagem…" }
        awaitText("ANALISANDO")
        tap(awaitText("Desligar"))
        awaitText("Microfone · recepção encerrada.")
        tap(awaitText("Ligar"))
        awaitText("Microfone · aguardando uma imagem…")
        tap(awaitText("Desligar"))
        awaitText("Microfone · recepção encerrada.")
        tap(awaitText("SSTV RX"))
        SystemClock.sleep(1_000) // Fechar o painel rola a tela, e o próximo toque erraria o botão.
        notes.add("OK | SSTV | usa o mesmo microfone sem interromper o espectro")

        screen.openAudioInput = { ToneInput() }
        tap(awaitText("Ligar"))
        awaitNode { it.text.startsWith("O microfone só está entregando silêncio.") }
        tap(awaitText("Desligar"))
        notes.add("OK | microfone bloqueado | aviso de silêncio depois de 3 s")

        chooseSource("Simulador")
        awaitText("Simulador  ▾")
        tap(awaitText("Ligar"))
        awaitText("RECEBENDO")
        awaitRange()
        tap(awaitText("Desligar"))
        notes.add("OK | microfone → simulador | espectro de volta a MHz")

        chooseSource("Servidor rtl_tcp")
        setDialogField(0, "127.0.0.1")
        setDialogField(1, "1234")
        clickDialog("Selecionar")
        awaitText("rtl_tcp  ▾")
        runOnMainSync { activity.finish() }
        waitForIdleSync()
        activity = open()
        awaitText("rtl_tcp  ▾")
        notes.add("OK | servidor rtl_tcp | continua configurado ao reabrir o app")
    }

    private fun awaitFrequencyControl() = awaitNode { it.description.startsWith("Ajustar frequência.") }

    private fun audioHz(text: String): Long =
        Regex("([0-9.]+) Hz").find(text)?.groupValues?.get(1)?.replace(".", "")?.toLongOrNull() ?: Long.MIN_VALUE

    /** Gera tons em tempo real no lugar do microfone. Sem tons, entrega silêncio digital. */
    private class ToneInput(private vararg val tones: Pair<Int, Double>) : AudioInput {
        override val rate = AUDIO_RATE
        private var sample = 0L

        override fun read(samples: FloatArray): Int {
            Thread.sleep(20)
            for (index in samples.indices) {
                samples[index] = tones.sumOf { (hz, amplitude) -> amplitude * sin(2 * PI * hz * sample / rate) }.toFloat()
                sample++
            }
            return samples.size
        }

        override fun close() = Unit
    }

    private fun verifySstv() {
        tap(awaitText("SSTV RX"))
        tap(awaitText("Microfone"))
        awaitText("Microfone · aguardando uma imagem…")
        notes.add("OK | microfone | AudioRecord entregou PCM ao decodificador SSTV")
        tap(awaitText("Parar"))

        val wav = File(targetContext.cacheDir, "robot36.wav")
        check(wav.isFile) { "Gravação de teste ausente no cache do app." }
        runOnMainSync { checkNotNull(find<SstvPanel>(activity.window.decorView)).openWav(Uri.fromFile(wav)) }
        awaitNode(timeoutMs = 45_000) { it.text.startsWith("Arquivo concluído · 1 imagem") }
        awaitNode { it.description == "Imagem recebida por SSTV" }
        notes.add("OK | WAV PCM16 | Robot 36 reconstruído e mostrado no painel")

        val port = sstvPort ?: return
        chooseSource("Servidor rtl_tcp")
        setDialogField(0, "127.0.0.1")
        setDialogField(1, port.toString())
        clickDialog("Selecionar")
        tap(awaitText("Áudio SDR"))
        awaitNode(timeoutMs = 60_000) { it.text == "Áudio SDR · Robot 36 · 240/240 linhas" }
        awaitNode { it.description == "Imagem recebida por SSTV" }
        notes.add("OK | rtl_tcp → receptor NFM → SSTV | quadro Robot 36 completo, 240 linhas no Android")
        tap(awaitText("Desligar"))
    }

    private fun verifyUsb() {
        awaitText("Microfone  ▾")
        notes.add("OK | fonte padrão | microfone, com o driver instalado e nenhum dongle conectado")
        chooseSource("RTL-SDR por USB (OTG)")
        awaitText("Conecte o dongle com um cabo OTG e toque em Ligar.")

        selectFrequency("145,430")
        tap(awaitText("AM"))
        tap(awaitText("SSTV RX"))
        awaitShown { it.text == "Áudio SDR · 145,4300 MHz AM · aguardando uma imagem…" }
        awaitText("RECEBENDO")
        tap(awaitStill { it.text == "SSTV RX" })
        SystemClock.sleep(1_000)
        notes.add("OK | SSTV por USB | um toque abre o driver, e a escuta continua depois dele")
        val range = awaitRange()
        check(abs(range.center - 145_415_000) <= 1_000 && abs(range.width - 960_000) <= 2_000)
        val level = awaitLevel { it > -20 }
        notes.add("OK | iqsrc:// → RESULT_OK → receptor | 960 kS/s, sinal AM em $level dBFS")
        SystemClock.sleep(3_000) // Preenche o waterfall para a captura de tela.
        screenshot("usb")

        selectFrequency("14,250")
        awaitRange { abs(it.center - 14_235_000) <= 1_000 }
        awaitLevel { it < -40 }
        selectFrequency("145,430")
        awaitLevel { it > -20 }
        notes.add("OK | ressintonia pelo driver | 145,430 → 14,250 → 145,430 MHz com o nível esperado em cada uma")

        tap(awaitText("Desligar"))
        awaitText("DESLIGADO")
        SystemClock.sleep(600)
        tap(awaitText("Ligar"))
        awaitText("RECEBENDO")
        awaitLevel { it > -20 }
        tap(awaitText("Desligar"))
        awaitText("DESLIGADO")
        notes.add("OK | desligar e ligar | driver recebeu o comando de saída e liberou o dongle")

        selectFrequency("446,000")
        tap(awaitText("Ligar"))
        awaitNode { it.text.startsWith("Nenhum dongle RTL-SDR encontrado.") }
        awaitText("DESLIGADO")
        notes.add("OK | sem dongle | orientação sobre OTG em português e receptor desligado")

        runOnMainSync { activity.finish() }
        waitForIdleSync()
        activity = open()
        awaitText("Microfone  ▾")
        notes.add("OK | reabrir sem dongle | volta ao microfone, mesmo com o USB escolhido da última vez")
    }

    private fun selectFrequency(mhz: String) {
        tap(awaitFrequency())
        setDialogField(0, mhz)
        clickDialog("Sintonizar")
        awaitFrequency { it == (mhz.replace(',', '.').toDouble() * 1e6).toLong() }
    }

    private fun awaitLevel(predicate: (Int) -> Boolean): Int {
        var level = 0
        awaitNode {
            val value = Regex("Nível RF  ·  (-?[0-9]+) dBFS").find(it.text)?.groupValues?.get(1)?.toInt()
            if (value != null) level = value
            value != null && predicate(value)
        }
        return level
    }

    private fun screenshot(name: String) {
        val file = File(targetContext.getExternalFilesDir(null), "$name.png")
        val image = checkNotNull(uiAutomation.takeScreenshot())
        file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private inline fun <reified T : View> find(root: View): T? {
        val queue = ArrayDeque(listOf(root))
        while (queue.isNotEmpty()) {
            val view = queue.removeFirst()
            if (view is T) return view
            if (view is ViewGroup) for (index in 0 until view.childCount) queue.add(view.getChildAt(index))
        }
        return null
    }

    private fun clickDialog(text: String) {
        val node = dialogNodes { it.text?.toString()?.equals(text, ignoreCase = true) == true }.first()
        check(node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Não foi possível selecionar $text." }
        awaitDialogGone()
    }

    private fun setDialogField(index: Int, text: String) {
        val fields = dialogNodes(index + 1) { it.className == "android.widget.EditText" }
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        check(fields[index].performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
    }

    private fun dialogNodes(count: Int = 1, predicate: (AccessibilityNodeInfo) -> Boolean): List<AccessibilityNodeInfo> {
        val deadline = SystemClock.uptimeMillis() + 15_000
        do {
            val nodes = mutableListOf<AccessibilityNodeInfo>()
            fun visit(node: AccessibilityNodeInfo) {
                if (predicate(node) && node.isVisibleToUser) nodes.add(node)
                for (index in 0 until node.childCount) node.getChild(index)?.let(::visit)
            }
            uiAutomation.rootInActiveWindow?.let(::visit)
            if (nodes.size >= count) return nodes
            SystemClock.sleep(140)
        } while (SystemClock.uptimeMillis() < deadline)
        error("Diálogo Android não abriu ou não exibiu o controle esperado.")
    }

    private fun verifyReceiver() {
        chooseSource("Simulador")
        awaitText("Simulador  ▾")
        tap(awaitText("Ligar"))
        awaitText("RECEBENDO")
        val full = awaitRange()
        check(full.width > 200_000)

        val plot = awaitNode { it.description.startsWith("Espectro e waterfall") }
        pinch(plot.bounds)
        val zoomed = awaitRange { it.width < full.width * 0.8 }
        notes.add("OK | pinça de dois dedos | ${full.width.toInt()} → ${zoomed.width.toInt()} Hz visíveis")

        swipe(plot.bounds, from = 0.72f, to = 0.31f)
        val right = awaitRange { it.center > zoomed.center + 2_000 }
        swipe(plot.bounds, from = 0.30f, to = 0.66f)
        val left = awaitRange { it.center < right.center - 2_000 }
        check(abs(right.width - zoomed.width) <= 2_000 && abs(left.width - zoomed.width) <= 2_000)
        check(abs(parseFrequency(awaitFrequency().text) - 145_430_000) < 1_000)
        notes.add("OK | arraste para ambos os lados | ${zoomed.center.toLong()} → ${right.center.toLong()} → ${left.center.toLong()} Hz")

        tap(awaitNode { it.text.startsWith("Zoom ") })
        awaitRange { abs(it.width - full.width) <= 2_000 }
        notes.add("OK | restauração do zoom | visão completa da captura")

        repeat(2) {
            val before = awaitRange()
            swipe(plot.bounds, from = 0.72f, to = 0.31f)
            awaitRange { it.center > before.center + full.width * 0.25 }
        }
        awaitNode { it.text.startsWith("VFO fora da faixa recebida") }
        check(abs(parseFrequency(awaitFrequency().text) - 145_430_000) < 1_000)
        tap(awaitNode { it.text.startsWith("Zoom ") })
        awaitRange { abs(it.center - full.center) <= 2_000 }
        awaitLevel { it > -40 }
        notes.add("OK | arraste sem zoom | recebeu a faixa vizinha, manteve o VFO e voltou a ele")

        pinch(plot.bounds, start = 0.012f, end = 0.16f, dragAfter = 0.2f)
        val narrow = awaitRange { it.width < full.width * 0.6 }
        SystemClock.sleep(500)
        val settled = awaitRange()
        swipe(plot.bounds, from = 0.70f, to = 0.35f, rise = 0.28f)
        awaitRange { it.center > settled.center + narrow.width * 0.2 }
        notes.add("OK | dedos juntos e arraste inclinado | ${narrow.width.toInt()} Hz visíveis, sem perder o gesto")
        tap(awaitNode { it.text.startsWith("Zoom ") })
        awaitRange { abs(it.center - full.center) <= 2_000 && abs(it.width - full.width) <= 2_000 }

        SystemClock.sleep(4_000)
        screenshot("simulador")
        tap(awaitText("Scanner"))
        dialogNodes { it.text?.toString() == "O que varrer?" }
        screenshot("scanner-escolha")
        clickDialog("Banda 2 m\n144,000 a 148,000 MHz")
        awaitNode { it.text.startsWith("Parado em 145,4300 MHz") }
        tap(awaitText("Próximo sinal"))
        awaitNode { it.text.startsWith("Parado em 145,6500 MHz") }
        awaitFrequency { it == 145_650_000L }
        notes.add("OK | scanner | parou em 145,430 MHz e seguiu para 145,650 MHz")
        tap(awaitText("Para nos sinais"))
        awaitNode { it.text.startsWith("Varrendo 144,000 a 148,000 MHz") }
        awaitNode { it.text.startsWith("Varrendo") && it.text.endsWith("6 sinais") }
        SystemClock.sleep(8_000)
        screenshot("scanner")
        val pick = awaitNode {
            it.text.endsWith("dBFS") && it.text.contains("MHz") && abs(parseFrequency(it.text) - 145_305_000) <= 2_000
        }
        val selected = parseFrequency(pick.text)
        tap(pick)
        val tuned = awaitFrequency { abs(it - selected) <= 100 }
        awaitText("Scanner parado  ·  6 sinais")
        tap(awaitText("Fechar lista"))
        notes.add("OK | varredura da banda | 6 sinais em 2 m, e o toque em ${pick.text} levou o VFO a ${tuned.text}")

        verifyScanTargets()

        selectFrequency("145,425")
        awaitRange { it.low < 145_425_000 && it.high > 145_425_000 }
        tap(awaitText("Auto sintonia"))
        val adjusted = awaitFrequency { abs(it - 145_430_000) <= 1_200 }
        notes.add("OK | auto sintonia | 145,425000 MHz → ${adjusted.text}")

        verifyColors()

        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        dialogNodes { it.text?.toString() == "Sair do SDR?" }
        screenshot("sair")
        clickDialog("Cancelar")
        awaitText("RECEBENDO")
        notes.add("OK | cancelar a saída | a recepção continua")
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        clickDialog("Sair")
        awaitClosed()
        notes.add("OK | Voltar durante a recepção | app encerrado e fora dos recentes")
        activity = open()
        tap(awaitNode { it.description == "Fechar o app" })
        clickDialog("Sair")
        awaitClosed()
        notes.add("OK | botão ✕ | app encerrado e fora dos recentes")
    }

    private fun verifyScanTargets() {
        fun choose(target: String) {
            SystemClock.sleep(700)
            tap(awaitText("Scanner"))
            dialogNodes { it.text?.toString() == "O que varrer?" }
            clickDialog(target)
        }
        choose("Faixa de frequências…\nEscolher de X a Y MHz")
        setDialogField(0, "145,75")
        setDialogField(1, "145,60")
        pressDialog("Varrer")
        dialogNodes { it.text?.toString() == "Faixa em MHz" }
        setDialogField(0, "145,60")
        setDialogField(1, "145,75")
        SystemClock.sleep(500)
        screenshot("scanner-faixa")
        clickDialog("Varrer")
        awaitNode { it.text.startsWith("Varrendo 145,600 a 145,750 MHz") }
        tap(awaitText("Só lista os sinais"))
        awaitNode { it.text.startsWith("Parado em 145,6500 MHz") }
        tap(awaitText("Ignorar"))
        awaitNode { it.text.startsWith("Parado em 145,7200 MHz") }
        tap(awaitText("Ignorar"))
        awaitNode { it.text.startsWith("Varrendo 145,600 a 145,750 MHz") && it.text.endsWith("2 sinais") }
        SystemClock.sleep(4_000)
        awaitNode { it.text.startsWith("Varrendo 145,600 a 145,750 MHz") && it.text.endsWith("2 sinais") }
        tap(awaitText("Parar scanner"))
        notes.add("OK | varredura de faixa | limites invertidos recusados, 145,60 a 145,75 MHz com 2 sinais, e Ignorar pulou os dois")

        choose("FRS\n22 canais")
        awaitNode { it.text.startsWith("Varrendo FRS") && it.text.endsWith("nenhum sinal") }
        SystemClock.sleep(3_000)
        awaitNode { it.text.startsWith("Varrendo FRS") && it.text.endsWith("nenhum sinal") }
        screenshot("scanner-frs")
        tap(awaitText("Parar scanner"))

        press("AM")
        selectFrequency("145,65")
        tap(awaitText("Memórias"))
        pressDialog("Salvar atual")
        setDialogField(0, "Teste AM")
        clickDialog("Salvar")
        press("NFM")
        selectFrequency("145,43")
        choose("Memórias salvas\n${DEFAULT_MEMORIES.size + 1} canais")
        // O simulador também transmite CW em 145,800, onde fica a memória da ISS.
        awaitNode { it.text.startsWith("Parado em Teste AM") }
        awaitFrequency { it == 145_650_000L }
        check(isSelected("AM"))
        awaitLevel { it > -40 }
        screenshot("scanner-memorias")
        tap(awaitText("Parar scanner"))
        notes.add("OK | varredura de FRS e memórias | nada nos 22 canais vazios, e parou na memória Teste AM no modo dela")
        press("NFM")
    }

    private fun verifyColors() {
        tap(awaitText("Cores"))
        awaitText("Automático")
        check(isSelected("Automático") && isSelected("PT2VHF"))
        press("Kiwi")
        val bar = awaitStill { it.description == "Contraste do waterfall" }
        tapAt(bar.bounds.left + bar.bounds.width() * 0.8f, bar.bounds.exactCenterY())
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (isSelected("Automático") && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(50)
        check(!isSelected("Automático") && isSelected("Kiwi")) { "O ajuste manual não desligou o automático" }
        tap(awaitText("Automático"))
        SystemClock.sleep(3_000)
        check(isSelected("Automático"))
        screenshot("cores")
        tap(awaitText("Cores"))
        notes.add("OK | cores do waterfall | paleta, contraste manual e volta ao automático")
    }

    private fun isSelected(text: String): Boolean {
        var selected = false
        runOnMainSync {
            fun visit(view: View): Boolean = when (view) {
                is TextView -> view.text.toString() == text && view.isShown && view.isSelected
                is ViewGroup -> (0 until view.childCount).any { visit(view.getChildAt(it)) }
                else -> false
            }
            selected = visit(activity.window.decorView)
        }
        return selected
    }

    private fun awaitClosed() {
        val tasks = targetContext.getSystemService(ActivityManager::class.java)
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (!activity.isDestroyed || tasks.appTasks.isNotEmpty()) {
            check(SystemClock.uptimeMillis() < deadline) {
                "O app não fechou: destruído=${activity.isDestroyed}, tarefas=${tasks.appTasks.size}"
            }
            SystemClock.sleep(100)
        }
    }

    private fun pinch(plot: Rect, start: Float = 0.08f, end: Float = 0.33f, dragAfter: Float = 0f) {
        val center = plot.centerX().toFloat()
        val y = plot.top + plot.height() * 0.28f
        val initial = plot.width() * start
        downTime = SystemClock.uptimeMillis()
        motion(MotionEvent.ACTION_DOWN, floatArrayOf(center - initial), y)
        val pointerDown = MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        motion(pointerDown, floatArrayOf(center - initial, center + initial), y)
        var distance = initial
        for (step in 1..12) {
            distance = initial + plot.width() * (end - start) * step / 12
            motion(MotionEvent.ACTION_MOVE, floatArrayOf(center - distance, center + distance), y)
            SystemClock.sleep(17)
        }
        val pointerUp = MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        motion(pointerUp, floatArrayOf(center - distance, center + distance), y)
        for (step in 1..8) if (dragAfter != 0f) {
            motion(MotionEvent.ACTION_MOVE, floatArrayOf(center - distance + plot.width() * dragAfter * step / 8), y)
            SystemClock.sleep(17)
        }
        motion(MotionEvent.ACTION_UP, floatArrayOf(center - distance + plot.width() * dragAfter), y)
    }

    /** [rise] inclina o arraste para cima, em fração da largura do gráfico. */
    private fun swipe(plot: Rect, from: Float, to: Float, rise: Float = 0f) {
        val start = plot.left + plot.width() * from
        val end = plot.left + plot.width() * to
        val y = plot.top + plot.height() * (if (rise == 0f) 0.28f else 0.85f)
        downTime = SystemClock.uptimeMillis()
        motion(MotionEvent.ACTION_DOWN, floatArrayOf(start), y)
        for (step in 1..10) {
            motion(MotionEvent.ACTION_MOVE, floatArrayOf(start + (end - start) * step / 10), y - plot.width() * rise * step / 10)
            SystemClock.sleep(18)
        }
        motion(MotionEvent.ACTION_UP, floatArrayOf(end), y - plot.width() * rise)
    }

    private fun tap(node: Node) = tapAt(node.bounds.centerX().toFloat(), node.bounds.centerY().toFloat())

    /** O foco volta ao app antes de a janela do diálogo sair da tela, e ela ainda receberia o próximo toque. */
    private fun awaitDialogGone() {
        SystemClock.sleep(300)
        val deadline = SystemClock.uptimeMillis() + 2_000 // Pode haver outro diálogo em seguida.
        while (!activity.hasWindowFocus() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(50)
        SystemClock.sleep(700)
    }

    private fun tapAt(x: Float, y: Float) {
        downTime = SystemClock.uptimeMillis()
        motion(MotionEvent.ACTION_DOWN, floatArrayOf(x), y)
        SystemClock.sleep(60)
        motion(MotionEvent.ACTION_UP, floatArrayOf(x), y)
    }

    private fun motion(action: Int, x: FloatArray, y: Float) {
        val pointers = Array(x.size) { index ->
            MotionEvent.PointerProperties().apply { id = index; toolType = MotionEvent.TOOL_TYPE_FINGER }
        }
        val points = Array(x.size) { index ->
            MotionEvent.PointerCoords().apply { this.x = x[index]; this.y = y; pressure = 1f; size = 1f }
        }
        val event = MotionEvent.obtain(
            downTime, SystemClock.uptimeMillis(), action, x.size, pointers, points,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0
        )
        try {
            check(uiAutomation.injectInputEvent(event, true)) { "Falha ao injetar evento de toque $action" }
        } finally {
            event.recycle()
        }
    }

    private fun awaitText(text: String) = awaitNode { it.text == text }

    private fun awaitFrequency(predicate: (Long) -> Boolean = { true }): Node = awaitNode {
        it.description.startsWith("Ajustar frequência.") && predicate(parseFrequency(it.text))
    }

    private fun awaitRange(predicate: (Range) -> Boolean = { true }): Range {
        var range: Range? = null
        awaitNode {
            val numbers = Regex("visível de ([0-9,]+) a ([0-9,]+) MHz").find(it.description)?.groupValues
            if (numbers == null) false else {
                val current = Range(parseFrequency(numbers[1]), parseFrequency(numbers[2]))
                if (predicate(current)) { range = current; true } else false
            }
        }
        return checkNotNull(range)
    }

    private fun awaitNode(timeoutMs: Long = 23_000, predicate: (Node) -> Boolean): Node {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        var nodes = emptyList<Node>()
        do {
            runOnMainSync { nodes = snapshot(activity.window.decorView) }
            nodes.firstOrNull(predicate)?.let { return it }
            runOnMainSync { reveal(activity.window.decorView, predicate) }
            SystemClock.sleep(130)
        } while (SystemClock.uptimeMillis() < deadline)
        error("Controle não encontrado: " + nodes.map { it.text }.filter { it.isNotBlank() }.joinToString(", "))
    }

    /** Espera o controle aparecer sem rolar a tela, como quem só olha para ela. */
    private fun awaitShown(predicate: (Node) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 23_000
        while (snapshotNow().none(predicate)) {
            check(SystemClock.uptimeMillis() < deadline) {
                "Fora da parte visível: " + snapshotNow().map { it.text }.filter { it.isNotBlank() }.joinToString(", ")
            }
            SystemClock.sleep(130)
        }
    }

    /** Espera o controle parar no lugar: um toque durante a rolagem ou o layout cairia fora dele. */
    private fun awaitStill(predicate: (Node) -> Boolean): Node {
        var previous = awaitNode(predicate = predicate)
        repeat(20) {
            SystemClock.sleep(200)
            val current = awaitNode(predicate = predicate)
            if (current.bounds == previous.bounds) return current
            previous = current
        }
        error("O controle não parou de se mover: ${previous.description}")
    }

    /** Rola até um controle que existe na tela, mas está fora da parte visível. */
    private fun reveal(view: View, predicate: (Node) -> Boolean): Boolean {
        if (!view.isShown) return false
        if (view.width > 0 && !view.getGlobalVisibleRect(Rect()) && predicate(node(view, Rect()))) {
            view.requestRectangleOnScreen(Rect(0, 0, view.width, view.height), true)
            return true
        }
        return view is ViewGroup && (0 until view.childCount).any { reveal(view.getChildAt(it), predicate) }
    }

    private fun node(view: View, bounds: Rect) =
        Node((view as? TextView)?.text.toString(), view.contentDescription?.toString().orEmpty(), bounds)

    private fun snapshotNow(): List<Node> {
        var nodes = emptyList<Node>()
        runOnMainSync { nodes = snapshot(activity.window.decorView) }
        return nodes
    }

    private fun snapshot(view: View): List<Node> = buildList {
        fun visit(element: View) {
            if (!element.isShown) return
            val bounds = Rect()
            if (element.getGlobalVisibleRect(bounds)) {
                add(node(element, bounds))
            }
            if (element is ViewGroup) for (i in 0 until element.childCount) visit(element.getChildAt(i))
        }
        visit(view)
    }

    private fun parseFrequency(text: String): Long {
        val number = Regex("[0-9]+,[0-9]+").find(text)?.value ?: return Long.MIN_VALUE
        return (number.replace(',', '.').toDouble() * 1e6).toLong()
    }

    private data class Node(val text: String, val description: String, val bounds: Rect)
    private data class Range(val low: Long, val high: Long) {
        val width get() = high - low
        val center get() = (high + low) / 2.0
    }
}

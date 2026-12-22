package io.github.alexpmr.sdrandroid

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import java.io.File
import kotlin.math.abs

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
            val intent = Intent().setClassName(targetContext.packageName, "${targetContext.packageName}.MainActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            activity = startActivitySync(intent)
            if (scenario == "sstv") verifySstv() else verifyReceiver()
        }
        success.exceptionOrNull()?.let { notes.add(it.stackTraceToString()) }
        results.putString("stream", "\n" + notes.joinToString("\n") + "\n")
        finish(if (success.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, results)
    }

    private fun verifySstv() {
        tap(awaitText("SSTV RX"))
        tap(awaitText("Microfone"))
        awaitText("Microfone · aguardando VIS…")
        notes.add("OK | microfone | AudioRecord entregou PCM ao decodificador SSTV")
        tap(awaitText("Parar"))

        val wav = File(targetContext.cacheDir, "robot36.wav")
        check(wav.isFile) { "Gravação de teste ausente no cache do app." }
        runOnMainSync { checkNotNull(findPanel(activity.window.decorView)).openWav(Uri.fromFile(wav)) }
        awaitNode(timeoutMs = 45_000) { it.text.startsWith("Arquivo concluído · 1 imagem") }
        awaitNode { it.description == "Imagem recebida por SSTV" }
        notes.add("OK | WAV PCM16 | Robot 36 reconstruído e mostrado no painel")

        val port = sstvPort ?: return
        tap(awaitNode { it.text.startsWith("Simulador") })
        clickDialog("Servidor rtl_tcp")
        setDialogField(0, "127.0.0.1")
        setDialogField(1, port.toString())
        clickDialog("Selecionar")
        tap(awaitText("Áudio SDR"))
        awaitText("Áudio SDR · ligue o receptor.")
        tap(awaitText("Ligar"))
        awaitNode(timeoutMs = 60_000) { it.text == "Áudio SDR · Robot 36 · 240/240 linhas" }
        awaitNode { it.description == "Imagem recebida por SSTV" }
        notes.add("OK | rtl_tcp → receptor NFM → SSTV | quadro Robot 36 completo, 240 linhas no Android")
        tap(awaitText("Desligar"))
    }

    private fun findPanel(view: View): SstvPanel? {
        if (view is SstvPanel) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                findPanel(view.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

    private fun clickDialog(text: String) {
        val node = dialogNodes { it.text?.toString()?.equals(text, ignoreCase = true) == true }.first()
        check(node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Não foi possível selecionar $text." }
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

        tap(awaitText("Scanner"))
        awaitNode { it.text.contains("sina") && it.text.endsWith("nesta janela") }
        val primary = awaitNode {
            it.text.contains("MHz") && it.text.contains("dBFS") &&
                abs(parseFrequency(it.text) - 145_430_000) <= 1_200
        }
        val secondary = awaitNode {
            it.text.contains("MHz") && it.text.contains("dBFS") &&
                abs(parseFrequency(it.text) - 145_304_000) <= 2_000
        }
        notes.add("OK | scanner | ${primary.text} e ${secondary.text}")

        val target = (145_425_000.0 - full.low) / full.width
        tapAt(plot.bounds.left + plot.bounds.width() * target.toFloat(), plot.bounds.centerY().toFloat())
        awaitText("145,425000 MHz")
        tap(awaitText("Auto sintonia"))
        val adjusted = awaitFrequency { abs(it - 145_430_000) <= 1_200 }
        notes.add("OK | auto sintonia | 145,425000 MHz → ${adjusted.text}")

        val pick = awaitNode { it.text == secondary.text || (
            it.text.contains("MHz") && it.text.contains("dBFS") &&
                abs(parseFrequency(it.text) - 145_304_000) <= 2_000
            ) }
        val selected = parseFrequency(pick.text)
        tap(pick)
        val tuned = awaitFrequency { abs(it - selected) <= 100 }
        notes.add("OK | tocar em resultado do scanner | VFO em ${tuned.text}")
        tap(awaitText("Desligar"))
        awaitText("DESLIGADO")
    }

    private fun pinch(plot: Rect) {
        val center = plot.centerX().toFloat()
        val y = plot.top + plot.height() * 0.28f
        val initial = plot.width() * 0.08f
        downTime = SystemClock.uptimeMillis()
        motion(MotionEvent.ACTION_DOWN, floatArrayOf(center - initial), y)
        val pointerDown = MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        motion(pointerDown, floatArrayOf(center - initial, center + initial), y)
        var distance = initial
        for (step in 1..12) {
            distance = initial + plot.width() * 0.25f * step / 12
            motion(MotionEvent.ACTION_MOVE, floatArrayOf(center - distance, center + distance), y)
            SystemClock.sleep(17)
        }
        val pointerUp = MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        motion(pointerUp, floatArrayOf(center - distance, center + distance), y)
        motion(MotionEvent.ACTION_UP, floatArrayOf(center - distance), y)
    }

    private fun swipe(plot: Rect, from: Float, to: Float) {
        val start = plot.left + plot.width() * from
        val end = plot.left + plot.width() * to
        val y = plot.top + plot.height() * 0.28f
        downTime = SystemClock.uptimeMillis()
        motion(MotionEvent.ACTION_DOWN, floatArrayOf(start), y)
        for (step in 1..10) {
            motion(MotionEvent.ACTION_MOVE, floatArrayOf(start + (end - start) * step / 10), y)
            SystemClock.sleep(18)
        }
        motion(MotionEvent.ACTION_UP, floatArrayOf(end), y)
    }

    private fun tap(node: Node) = tapAt(node.bounds.centerX().toFloat(), node.bounds.centerY().toFloat())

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
            SystemClock.sleep(130)
        } while (SystemClock.uptimeMillis() < deadline)
        error("Controle não encontrado: " + nodes.map { it.text }.filter { it.isNotBlank() }.joinToString(", "))
    }

    private fun snapshot(view: View): List<Node> = buildList {
        fun visit(element: View) {
            if (!element.isShown) return
            val bounds = Rect()
            if (element.getGlobalVisibleRect(bounds)) {
                add(Node((element as? TextView)?.text.toString(), element.contentDescription?.toString().orEmpty(), bounds))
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

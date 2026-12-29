package com.clarice.wakevoice

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ClariceWatchService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: ClariceWatchService? = null
            private set

        private val SENSITIVE_HINTS = listOf(
            "senha", "password", "passcode", "pin", "cvv", "cvc",
            "token", "otp", "verificacao", "pix", "cartao", "credit card"
        )

        fun isAccessibilityEnabled(context: Context): Boolean {
            return try {
                val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
                val enabled = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                enabled.any { it.resolveInfo?.serviceInfo?.packageName == context.packageName }
            } catch (_: Exception) {
                false
            }
        }
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .build()

    private var worker: ScheduledExecutorService? = null
    private val busy = AtomicBoolean(false)
    private var lastReportedHash: String = ""
    private var lastReportAtMs: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        worker = Executors.newSingleThreadScheduledExecutor()
        worker?.scheduleWithFixedDelay({
            try {
                tickWatchLoop()
            } catch (_: Exception) {
            }
        }, 400L, 450L, TimeUnit.MILLISECONDS)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!WakeWordService.isWatchAuthorized()) return
        val now = System.currentTimeMillis()
        if (now - lastReportAtMs < 280L) return
        worker?.execute {
            try {
                pushCurrentScreenIfChanged(force = false)
            } catch (_: Exception) {
            }
        }
    }

    override fun onInterrupt() {
        // Interruption leaves no lingering gestures
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        worker?.shutdownNow()
        worker = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        worker?.shutdownNow()
        worker = null
        super.onDestroy()
    }

    private fun isNodeSensitive(node: AccessibilityNodeInfo): Boolean {
        if (node.isPassword) return true
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) node.hintText?.toString().orEmpty() else ""
        val blob = "${node.text ?: ""} ${node.contentDescription ?: ""} $hint ${node.viewIdResourceName ?: ""}"
            .lowercase(Locale.getDefault())
        return SENSITIVE_HINTS.any { blob.contains(it) }
    }

    private fun collectSnapshot(): JSONObject {
        val root = rootInActiveWindow ?: return JSONObject()
        val pkg = root.packageName?.toString().orEmpty()
        val editables = JSONArray()
        val clickables = JSONArray()
        val listItems = JSONArray()
        val scrollables = JSONArray()
        var visited = 0

        fun walk(node: AccessibilityNodeInfo?, depth: Int, inList: Boolean) {
            if (node == null || depth > 14 || visited >= 160) return
            visited += 1
            if (isNodeSensitive(node)) return

            val cls = node.className?.toString().orEmpty()
            val text = node.text?.toString()?.trim().orEmpty().take(160)
            val desc = node.contentDescription?.toString()?.trim().orEmpty().take(160)
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                node.hintText?.toString()?.trim().orEmpty().take(100)
            } else ""
            val viewId = node.viewIdResourceName.orEmpty().take(96)
            val bounds = Rect().also { node.getBoundsInScreen(it) }.toShortString()
            val isListContainer = cls.contains("RecyclerView") || cls.contains("ListView") || cls.contains("GridView")

            val entry = JSONObject()
                .put("node_id", "n_$visited")
                .put("view_id", viewId)
                .put("class_name", cls)
                .put("text", text)
                .put("content_desc", desc)
                .put("hint", hint)
                .put("clickable", node.isClickable)
                .put("editable", node.isEditable)
                .put("scrollable", node.isScrollable)
                .put("bounds", bounds)

            if (node.isEditable && editables.length() < 8) {
                entry.put("index", editables.length() + 1)
                editables.put(entry)
            } else if (node.isScrollable && scrollables.length() < 6) {
                entry.put("index", scrollables.length() + 1)
                scrollables.put(entry)
            } else if ((text.isNotBlank() || desc.isNotBlank()) && (node.isClickable || inList)) {
                if (inList && node.isClickable && listItems.length() < 12) {
                    entry.put("index", listItems.length() + 1)
                    listItems.put(entry)
                } else if (node.isClickable && clickables.length() < 24) {
                    entry.put("index", clickables.length() + 1)
                    clickables.put(entry)
                }
            }

            for (i in 0 until node.childCount) {
                val ch = node.getChild(i) ?: continue
                walk(ch, depth + 1, inList || isListContainer)
                try { ch.recycle() } catch (_: Exception) {}
            }
        }

        walk(root, 0, false)
        try { root.recycle() } catch (_: Exception) {}

        return JSONObject()
            .put("package_name", pkg)
            .put("window_title", pkg)
            .put("editables", editables)
            .put("clickables", clickables)
            .put("list_items", listItems)
            .put("scrollables", scrollables)
            .put("ts", System.currentTimeMillis() / 1000.0)
    }

    private fun pushCurrentScreenIfChanged(force: Boolean): String {
        val audioUrl = WakeWordService.getEndpointUrl(this)
        val stateUrl = WakeWordService.deriveRouteUrl(audioUrl, "watch/state")
        val snap = collectSnapshot()
        val sig = "${snap.optString("package_name")}|${snap.optJSONArray("editables")?.length()}|${snap.optJSONArray("list_items")?.length()}|${snap.optJSONArray("clickables")?.length()}"
        if (!force && sig == lastReportedHash && (System.currentTimeMillis() - lastReportAtMs) < 1800L) {
            return sig
        }
        lastReportedHash = sig
        lastReportAtMs = System.currentTimeMillis()
        val reqBuilder = Request.Builder()
            .url(stateUrl)
            .post(snap.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        val watchTok = WakeWordService.getWatchToken(this)
        if (watchTok.isNotBlank()) reqBuilder.addHeader("X-Clarice-Watch-Token", watchTok)
        client.newCall(reqBuilder.build()).execute().use { }
        return sig
    }

    private fun tickWatchLoop() {
        if (!WakeWordService.isWatchAuthorized()) return
        if (!busy.compareAndSet(false, true)) return
        try {
            pushCurrentScreenIfChanged(force = false)
            val audioUrl = WakeWordService.getEndpointUrl(this)
            val nextUrl = WakeWordService.deriveRouteUrl(audioUrl, "watch/next_action")
            val watchTok = WakeWordService.getWatchToken(this)
            val reqBuilder = Request.Builder().url(nextUrl).get()
            if (watchTok.isNotBlank()) reqBuilder.addHeader("X-Clarice-Watch-Token", watchTok)
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return
                val data = JSONObject(resp.body?.string().orEmpty())
                if (!data.optBoolean("has_action", false)) return
                val action = data.optJSONObject("action") ?: return
                val result = performWatchAction(action)
                val resUrl = WakeWordService.deriveRouteUrl(audioUrl, "watch/action_result")
                val resReqBuilder = Request.Builder()
                    .url(resUrl)
                    .post(result.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                if (watchTok.isNotBlank()) resReqBuilder.addHeader("X-Clarice-Watch-Token", watchTok)
                client.newCall(resReqBuilder.build()).execute().use { }
            }
        } finally {
            busy.set(false)
        }
    }

    private fun findFirstNode(root: AccessibilityNodeInfo?, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (root == null) return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(root)
        var guard = 0
        while (queue.isNotEmpty() && guard < 180) {
            guard += 1
            val cur = queue.removeFirst()
            if (!isNodeSensitive(cur) && predicate(cur)) {
                return cur
            }
            for (i in 0 until cur.childCount) {
                cur.getChild(i)?.let { queue.addLast(it) }
            }
            if (cur !== root) try { cur.recycle() } catch (_: Exception) {}
        }
        return null
    }

    private fun performClickNode(node: AccessibilityNodeInfo?): Boolean {
        var target: AccessibilityNodeInfo? = node ?: return false
        var steps = 0
        while (target != null && !target.isClickable && steps < 5) {
            target = target.parent
            steps += 1
        }
        return target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    private fun setNodeTextAndSubmit(node: AccessibilityNodeInfo, text: String, submit: Boolean): Boolean {
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (ok && submit) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }
            SystemClock.sleep(220)
            val root2 = rootInActiveWindow
            val submitBtn = findFirstNode(root2) { n ->
                if (!n.isClickable || n.isEditable) return@findFirstNode false
                val b = "${n.text ?: ""} ${n.contentDescription ?: ""} ${n.viewIdResourceName ?: ""}".lowercase(Locale.getDefault())
                b.contains("search") || b.contains("pesquis") || b.contains("buscar") || b.contains("enviar") || b.contains("ir")
            }
            submitBtn?.let { performClickNode(it) }
        }
        return ok
    }

    private fun performWatchAction(action: JSONObject): JSONObject {
        val actionId = action.optString("action_id", "")
        val kind = action.optString("kind", "")
        val beforeHash = lastReportedHash
        var ok = false
        var msg = ""

        when (kind) {
            "back" -> {
                ok = performGlobalAction(GLOBAL_ACTION_BACK)
                msg = if (ok) "Voltei uma tela." else "Falha ao voltar."
            }
            "home" -> {
                ok = performGlobalAction(GLOBAL_ACTION_HOME)
                msg = if (ok) "Tela inicial aberta." else "Falha ao abrir início."
            }
            "media_key" -> {
                val cmd = action.optString("command", "play_pause")
                val keyCode = when (cmd) {
                    "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
                    "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
                    "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
                    "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                    else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                }
                val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
                ok = true
                msg = "Comando de mídia $cmd executado."
            }
            "scroll" -> {
                val forward = action.optString("direction", "down") != "up"
                val root = rootInActiveWindow
                val scr = findFirstNode(root) { it.isScrollable }
                if (scr != null) {
                    ok = scr.performAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                    msg = if (ok) "Tela rolada." else "Não foi possível rolar."
                } else {
                    msg = "Nenhuma lista rolável na tela."
                }
            }
            "search_type", "type_text" -> {
                val q = action.optString("query", action.optString("text", ""))
                val submit = action.optBoolean("submit", kind == "search_type")
                val root = rootInActiveWindow
                val edit = findFirstNode(root) { it.isEditable }
                if (edit != null) {
                    ok = setNodeTextAndSubmit(edit, q, submit)
                    msg = if (ok) "Texto inserido: $q" else "Falha ao digitar no campo."
                } else {
                    msg = "Campo editável não disponível."
                }
            }
            "focus_search_and_type" -> {
                val q = action.optString("query", "")
                val submit = action.optBoolean("submit", true)
                val root = rootInActiveWindow
                val searchIcon = findFirstNode(root) { n ->
                    val b = "${n.text ?: ""} ${n.contentDescription ?: ""} ${n.viewIdResourceName ?: ""}".lowercase(Locale.getDefault())
                    (n.isClickable || n.parent?.isClickable == true) &&
                        (b.contains("search") || b.contains("pesquis") || b.contains("buscar"))
                }
                if (searchIcon != null && performClickNode(searchIcon)) {
                    SystemClock.sleep(480)
                    val root2 = rootInActiveWindow
                    val edit = findFirstNode(root2) { it.isEditable }
                    if (edit != null) {
                        ok = setNodeTextAndSubmit(edit, q, submit)
                        msg = if (ok) "Busca executada." else "Falha ao preencher busca."
                    } else {
                        msg = "Campo de busca não abriu após toque."
                    }
                } else {
                    msg = "Botão de busca não localizado na tela."
                }
            }
            "clear_text" -> {
                val root = rootInActiveWindow
                val edit = findFirstNode(root) { it.isEditable }
                ok = edit?.let { setNodeTextAndSubmit(it, "", false) } == true
                msg = if (ok) "Campo limpo." else "Nenhum campo editável encontrado."
            }
            "click_target" -> {
                val targetIndex = action.optInt("index", -1)
                val targetLabel = action.optString("label", "").trim().lowercase(Locale.getDefault())
                val root = rootInActiveWindow
                if (targetIndex > 0) {
                    val items = mutableListOf<AccessibilityNodeInfo>()
                    val queue = ArrayDeque<AccessibilityNodeInfo>()
                    if (root != null) queue.addLast(root)
                    while (queue.isNotEmpty() && items.size < 12) {
                        val cur = queue.removeFirst()
                        if (!isNodeSensitive(cur)) {
                            val txt = "${cur.text ?: ""} ${cur.contentDescription ?: ""}".trim()
                            if (cur.isClickable && txt.length >= 4 && !cur.isEditable) {
                                items.add(cur)
                            }
                            for (i in 0 until cur.childCount) cur.getChild(i)?.let { queue.addLast(it) }
                        }
                    }
                    val chosen = items.getOrNull(targetIndex - 1)
                    ok = chosen != null && performClickNode(chosen)
                    msg = if (ok) "Item $targetIndex aberto." else "Item $targetIndex não localizado na tela."
                } else if (targetLabel.isNotBlank()) {
                    val match = findFirstNode(root) { n ->
                        val b = "${n.text ?: ""} ${n.contentDescription ?: ""}".lowercase(Locale.getDefault())
                        b.contains(targetLabel)
                    }
                    ok = match != null && performClickNode(match)
                    msg = if (ok) "Toque em $targetLabel realizado." else "Elemento $targetLabel não encontrado."
                }
            }
        }

        SystemClock.sleep(220)
        val afterScreen = collectSnapshot()
        pushCurrentScreenIfChanged(force = true)
        return JSONObject()
            .put("action_id", actionId)
            .put("ok", ok)
            .put("message", msg)
            .put("before_hash", beforeHash)
            .put("after_screen", afterScreen)
    }
}

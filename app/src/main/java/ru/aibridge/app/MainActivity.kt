package ru.aibridge.app

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.ValueCallback
import android.content.Intent
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebMessageCompat
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/** One visible chat coordinating two first-party web sessions. */
class MainActivity : Activity() {
    private data class ChatMessage(val author: String, val body: String)

    private lateinit var transcript: LinearLayout
    private lateinit var chatScroll: ScrollView
    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var chatGpt: WebView
    private lateinit var qwen: WebView
    private lateinit var mainRoot: FrameLayout
    private lateinit var agentHost: FrameLayout
    private val capabilityStarted = mutableSetOf<String>()
    private val capabilityReports = mutableMapOf<String, String>()
    private val messagePurpose = mutableMapOf<String, String>()
    private val connected = mutableSetOf<String>()
    private val setupConfirmed = mutableSetOf<String>()
    private val messages = mutableListOf<ChatMessage>()
    private var handoffCount = 0
    private val maxHandoffs = 12
    private var currentTask = ""
    private var currentCoordinator = "ChatGPT"
    private var nextStarter = "ChatGPT"
    private var taskActive = false
    private var setupComplete = false
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private val fileChooserRequest = 7301

    private val bridgeListener = object : WebViewCompat.WebMessageListener {
        override fun onPostMessage(
            view: WebView,
            message: WebMessageCompat,
            sourceOrigin: Uri,
            isMainFrame: Boolean,
            replyProxy: JavaScriptReplyProxy
        ) {
            if (!isMainFrame) return
            val host = sourceOrigin.host ?: return
            val payload = runCatching { JSONObject(message.data ?: "") }.getOrNull() ?: return
            val agent = payload.optString("agent")
            if ((agent == "ChatGPT" && host != "chatgpt.com") || (agent == "Qwen" && host != "chat.qwen.ai")) return
            val kind = payload.optString("kind")
            val body = payload.optString("payload")
            runOnUiThread {
                when (kind) {
                    "ready" -> {
                        connected.add(agent)
                        status.text = "Интерфейс $agent найден. Ожидаю ответ-подтверждение…"
                        if (agent !in capabilityStarted) startCapabilityHandshake(agent)
                    }
                    "login_required" -> {
                        connected.remove(agent)
                        capabilityStarted.remove(agent)
                        capabilityReports.remove(agent)
                        setupConfirmed.remove(agent)
                        setupComplete = false
                        status.text = "$agent: требуется вход или чат ещё не готов"
                    }
                    "sent" -> status.text = "$agent: сообщение отправлено"
                    "response" -> onAgentResponse(agent, body)
                    "error" -> handleAgentFailure(agent, body)
                    "timeout" -> handleAgentFailure(agent, body)
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CookieManager.getInstance().setAcceptCookie(true)
        buildChatUi()
        val agents = FrameLayout(this).apply {
            // Keep both web sessions at a real viewport size. A 2x2 WebView causes
            // responsive sites to hide their composer and can break DOM automation.
            translationX = -10000f
            isClickable = false
            isFocusable = false
        }
        agentHost = agents
        chatGpt = makeAgent("ChatGPT", "https://chatgpt.com/")
        qwen = makeAgent("Qwen", "https://chat.qwen.ai/")
        agents.addView(chatGpt, FrameLayout.LayoutParams(-1, -1))
        agents.addView(qwen, FrameLayout.LayoutParams(-1, -1))
        mainRoot.addView(agents, FrameLayout.LayoutParams(-1, -1))
        setContentView(mainRoot)
        addMessage("AI Bridge", "Напиши задачу. Сначала войди в оба аккаунта через меню ⋮. После подключения нейросети обменяются возможностями и смогут передавать работу друг другу.")
        restoreMessages(savedInstanceState)
    }

    private fun buildChatUi() {
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(17, 24, 39))
        }
        mainRoot = root
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 14, 16, 10)
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(TextView(this).apply { text = "AI Bridge"; textSize = 23f; setTextColor(Color.WHITE) }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(Button(this).apply { text = "⋮"; setOnClickListener { showMenu() } })
        status = TextView(this).apply { text = "Подключение ChatGPT и Qwen…"; textSize = 12f; setTextColor(Color.LTGRAY); setPadding(2, 5, 2, 8) }
        chatScroll = ScrollView(this).apply { isFillViewport = true }
        transcript = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        chatScroll.addView(transcript)
        val composer = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        input = EditText(this).apply {
            hint = "Напиши задачу…"; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
            setBackgroundColor(Color.rgb(35, 45, 62)); minLines = 1; maxLines = 5; setPadding(12, 9, 12, 9)
        }
        composer.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        composer.addView(Button(this).apply { text = "➤"; contentDescription = "Отправить"; setOnClickListener { submit() } })
        content.addView(header)
        content.addView(status)
        content.addView(chatScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        content.addView(composer)
        root.addView(content, FrameLayout.LayoutParams(-1, -1))
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun makeAgent(name: String, url: String): WebView = WebView(this).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.loadsImagesAutomatically = true
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            val origin = if (name == "ChatGPT") "https://chatgpt.com" else "https://chat.qwen.ai"
            WebViewCompat.addWebMessageListener(this, "AIBridge", setOf(origin), bridgeListener)
        } else {
            addMessage("AI Bridge", "Эта версия Android System WebView не поддерживает безопасный канал связи. Обнови Android System WebView.")
        }
        webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: WebChromeClient.FileChooserParams
            ): Boolean {
                this@MainActivity.fileChooserCallback?.onReceiveValue(null)
                this@MainActivity.fileChooserCallback = filePathCallback
                return try {
                    val intent = fileChooserParams.createIntent()
                    startActivityForResult(intent, fileChooserRequest)
                    true
                } catch (_: Exception) {
                    this@MainActivity.fileChooserCallback = null
                    filePathCallback.onReceiveValue(null)
                    false
                }
            }
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                return request.url.scheme != "https"
            }
            override fun onPageFinished(view: WebView, pageUrl: String) {
                val allowed = if (name == "ChatGPT") pageUrl.startsWith("https://chatgpt.com/") else pageUrl.startsWith("https://chat.qwen.ai/")
                if (allowed) view.evaluateJavascript(DomAdapter.script(name), null)
            }
        }
        loadUrl(url)
    }

    private fun showMenu() {
        val options = arrayOf("Войти в ChatGPT", "Войти в Qwen", "Статус подключений", "Повторить подключение", "Остановить обмен", "Очистить переписку")
        android.app.AlertDialog.Builder(this).setTitle("AI Bridge").setItems(options) { _, which ->
            when (which) {
                0 -> showLoginPage("ChatGPT")
                1 -> showLoginPage("Qwen")
                2 -> android.app.AlertDialog.Builder(this).setMessage(
                    "Интерфейс ChatGPT: ${if ("ChatGPT" in connected) "найден" else "не найден"}\n" +
                    "Интерфейс Qwen: ${if ("Qwen" in connected) "найден" else "не найден"}\n" +
                    "Паспорт ChatGPT: ${if ("ChatGPT" in capabilityReports) "получен" else "ожидается"}\n" +
                    "Паспорт Qwen: ${if ("Qwen" in capabilityReports) "получен" else "ожидается"}\n" +
                    "Подтверждение ChatGPT: ${if ("ChatGPT" in setupConfirmed) "получено" else "ожидается"}\n" +
                    "Подтверждение Qwen: ${if ("Qwen" in setupConfirmed) "получено" else "ожидается"}\n" +
                    "Обмен возможностями: ${if (setupComplete) "завершён" else "не завершён"}"
                ).setPositiveButton("OK", null).show()
                3 -> reconnectAgents()
                4 -> stopTask()
                5 -> android.app.AlertDialog.Builder(this).setMessage("Удалить историю сообщений этого приложения?")
                    .setNegativeButton("Отмена", null).setPositiveButton("Очистить") { _, _ -> messages.clear(); transcript.removeAllViews(); persistMessages() }.show()
            }
        }.show()
    }

    private fun showLoginPage(agent: String) {
        val web = if (agent == "ChatGPT") chatGpt else qwen
        (web.parent as? ViewGroup)?.removeView(web)
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE) }
        page.addView(Button(this).apply {
            text = "← Вернуться в общий чат"
            setOnClickListener {
                (web.parent as? ViewGroup)?.removeView(web)
                agentHost.addView(web, FrameLayout.LayoutParams(-1, -1))
                setContentView(mainRoot)
                web.evaluateJavascript("window.__aiBridgeReadyUrl = null; ${DomAdapter.script(agent)}", null)
            }
        }, LinearLayout.LayoutParams(-1, -2))
        page.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(page)
    }

    private fun submit() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        if (!setupComplete) {
            addMessage("AI Bridge", "Сначала войди в ChatGPT и Qwen через меню ⋮. Я не буду отправлять задачу, пока оба участника не подтвердят подключение.")
            return
        }
        if (taskActive) {
            addMessage("AI Bridge", "Предыдущая задача ещё выполняется. Дождись её завершения, чтобы не смешивать ответы.")
            return
        }
        input.setText("")
        currentTask = text
        taskActive = true
        handoffCount = 0
        currentCoordinator = nextStarter
        nextStarter = if (nextStarter == "ChatGPT") "Qwen" else "ChatGPT"
        addMessage("Ты", text)
        val peer = if (currentCoordinator == "ChatGPT") "Qwen" else "ChatGPT"
        val handoffTag = if (peer == "Qwen") "TO_QWEN" else "TO_CHATGPT"
        val prompt = """Ты — первый участник, принявший новую задачу в AI Bridge. Второй участник — твой равноправный коллега.
            Ваша общая цель — выполнить запрос пользователя и проверить результат. Используй паспорт возможностей, которым вы обменялись при запуске.
            Сам решай, что выполнить самому, а что поручить коллеге. Для передачи ему подзадачи используй точный блок [$handoffTag]текст задания[/$handoffTag].
            Если коллега передал тебе работу, выполни её и продолжи общий процесс. Не выдумывай действия и возможности коллеги. Не утверждай о сборке, запуске, тестировании или изменении файлов, если реально этого не сделал.
            Когда задача полностью завершена, начни итоговый ответ маркером [FINAL].
            Запрос пользователя:
            $text""".trimIndent()
        status.text = "Задачу принял $currentCoordinator. Команда распределяет работу…"
        sendTo(currentCoordinator, prompt, "task")
    }

    private fun startCapabilityHandshake(agent: String) {
        val prompt = """Ты подключён к AI Bridge вместе со второй нейросетью. Составь компактный паспорт текущей веб-сессии.
            Укажи только то, что реально доступно прямо сейчас: анализ кода, веб-поиск, чтение/загрузка файлов, выполнение кода/терминал, доступ к браузеру/компьютеру, создание файлов и ограничения.
            Для каждого пункта укажи ДОСТУПНО / НЕДОСТУПНО / НЕИЗВЕСТНО. Разделяй возможности модели и реально доступные инструменты сайта. Не делай предположений о тарифе и не утверждай, что запускал инструменты.
            Ответ начни с CAPABILITY_REPORT.""".trimIndent()
        if (sendTo(agent, prompt, "capability")) capabilityStarted.add(agent)
    }

    private fun sendTo(agent: String, text: String, purpose: String): Boolean {
        val web = if (agent == "ChatGPT") chatGpt else qwen
        messagePurpose[agent] = purpose
        val encoded = JSONObject.quote(text)
        web.evaluateJavascript("(window.__aiBridgeSend ? window.__aiBridgeSend($encoded) : false)") { result ->
            val ok = result == "true"
            if (!ok) {
                runOnUiThread {
                    messagePurpose[agent] = purpose
                    handleAgentFailure(agent, "не удалось отправить сообщение. Проверь авторизацию и попробуй войти на сайт повторно.")
                }
            }
        }
        return true
    }

    private fun onAgentResponse(agent: String, response: String) {
        if (response.isBlank()) return
        addMessage(agent, response)
        val purpose = messagePurpose[agent] ?: "task"
        if (purpose == "capability") {
            capabilityReports[agent] = response
            if (capabilityReports.keys.containsAll(listOf("ChatGPT", "Qwen"))) {
                val context = """Профили участников AI Bridge (сообщения получены из их текущих веб-сессий):
                    ChatGPT:
                    ${capabilityReports["ChatGPT"]}
                    Qwen:
                    ${capabilityReports["Qwen"]}
                    Используй только подтверждённые возможности. Если инструмент недоступен одному, передай соответствующую работу другому. Если не уверен — запроси проверку у коллеги.""".trimIndent()
                setupConfirmed.clear()
                sendTo("ChatGPT", context, "setup")
                sendTo("Qwen", context, "setup")
                status.text = "Паспорта возможностей переданы обоим участникам…"
            } else status.text = "Получен профиль $agent. Ожидаю второго участника…"
            return
        }
        if (purpose == "setup") {
            setupConfirmed.add(agent)
            if (setupConfirmed.containsAll(listOf("ChatGPT", "Qwen"))) {
                setupComplete = true
                status.text = "Оба участника подключены. Можно ставить задачу."
                addMessage("AI Bridge", "ChatGPT и Qwen обменялись паспортами возможностей. Общий чат готов.")
            } else status.text = "Профиль возможностей принят участником $agent…"
            return
        }

        val handoffToQwen = if (agent == "ChatGPT") extractBlock(response, "TO_QWEN") else null
        val handoffToChatGpt = if (agent == "Qwen") extractBlock(response, "TO_CHATGPT") else null
        if (!handoffToQwen.isNullOrBlank() || !handoffToChatGpt.isNullOrBlank()) {
            if (handoffCount >= maxHandoffs) {
                status.text = "Остановлено: достигнут лимит передач между участниками."
                addMessage("AI Bridge", status.text.toString())
                taskActive = false
                return
            }
            handoffCount++
            if (!handoffToQwen.isNullOrBlank()) {
                status.text = "ChatGPT передаёт часть работы Qwen ($handoffCount/$maxHandoffs)…"
                sendTo("Qwen", "Ты работаешь в одной команде с ChatGPT. Выполни переданную подзадачу, верни проверяемые выводы, патчи или замечания. Если нужен ответ ChatGPT, используй [TO_CHATGPT]...[/TO_CHATGPT]. Не утверждай, что запускала код без фактического запуска.\n\nПодзадача:\n$handoffToQwen", "task")
            } else {
                status.text = "Qwen передаёт часть работы ChatGPT ($handoffCount/$maxHandoffs)…"
                sendTo("ChatGPT", "Qwen передала тебе подзадачу. Выполни её и верни результат в общий процесс. При необходимости можешь снова поручить Qwen проверку через [TO_QWEN]...[/TO_QWEN].\n\nПодзадача:\n$handoffToChatGpt", "task")
            }
            return
        }

        if (response.contains("[FINAL]")) {
            taskActive = false
            status.text = "Задача завершена. Можно отправить следующую."
            return
        }

        if (agent == "Qwen") {
            if (!continueWithinLimit()) return
            status.text = "Qwen передала результат ChatGPT для объединения…"
            sendTo("ChatGPT", "Результат Qwen по текущей задаче:\n$response\n\nПродолжи общий процесс. Проверь выводы и при необходимости передай Qwen следующий этап блоком [TO_QWEN]...[/TO_QWEN]. Если задача полностью готова, выдай итог с маркером [FINAL]. Исходный запрос пользователя:\n$currentTask", "task")
            return
        }

        if (currentCoordinator == "Qwen") {
            if (!continueWithinLimit()) return
            status.text = "ChatGPT подготовил результат. Возвращаю Qwen на итоговую проверку…"
            sendTo("Qwen", "ChatGPT подготовил промежуточный результат:\n$response\n\nПроверь его, исправь ошибки или укажи, что проверено. Если всё готово, выдай итог с маркером [FINAL]. Исходная задача:\n$currentTask", "task")
            return
        }

        status.text = "Ответ получен. Задача приостановлена до следующего сообщения."
        taskActive = false
    }

    private fun continueWithinLimit(): Boolean {
        if (handoffCount >= maxHandoffs) {
            status.text = "Остановлено: достигнут лимит передач между участниками."
            addMessage("AI Bridge", status.text.toString())
            taskActive = false
            return false
        }
        handoffCount++
        return true
    }

    private fun extractBlock(text: String, tag: String): String? {
        return Regex("(?s)\\[$tag\\](.*?)\\[/$tag\\]").find(text)?.groupValues?.get(1)?.trim()
    }

    private fun addMessage(author: String, body: String) {
        messages.add(ChatMessage(author, body))
        val item = TextView(this).apply {
            text = "$author\n$body"; textSize = 14f; setTextColor(Color.WHITE)
            setBackgroundColor(if (author == "Ты") Color.rgb(38, 63, 91) else Color.rgb(31, 41, 58))
            setPadding(13, 10, 13, 10)
        }
        transcript.addView(item, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 5, 0, 5) })
        chatScroll.post { chatScroll.fullScroll(ScrollView.FOCUS_DOWN) }
        persistMessages()
    }

    private fun persistMessages() {
        val arr = org.json.JSONArray()
        messages.takeLast(250).forEach { arr.put(JSONObject().put("author", it.author).put("body", it.body)) }
        getSharedPreferences("bridge", MODE_PRIVATE).edit().putString("messages", arr.toString()).apply()
    }

    private fun restoreMessages(state: Bundle?) {
        if (messages.size > 1) return
        val raw = getSharedPreferences("bridge", MODE_PRIVATE).getString("messages", null) ?: return
        val arr = runCatching { org.json.JSONArray(raw) }.getOrNull() ?: return
        if (arr.length() == 0) return
        transcript.removeAllViews(); messages.clear()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val author = obj.optString("author")
            val body = obj.optString("body")
            messages.add(ChatMessage(author, body))
            val item = TextView(this).apply {
                text = "$author\n$body"; textSize = 14f; setTextColor(Color.WHITE)
                setBackgroundColor(if (author == "Ты") Color.rgb(38, 63, 91) else Color.rgb(31, 41, 58))
                setPadding(13, 10, 13, 10)
            }
            transcript.addView(item, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 5, 0, 5) })
        }
        chatScroll.post { chatScroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    private fun handleAgentFailure(agent: String, message: String) {
        status.text = "$agent: $message"
        addMessage("AI Bridge", "$agent: $message")
        when (messagePurpose[agent]) {
            "capability" -> capabilityStarted.remove(agent)
            "setup" -> {
                setupComplete = false
                setupConfirmed.remove(agent)
            }
            "task" -> taskActive = false
        }
    }

    private fun reconnectAgents() {
        taskActive = false
        setupComplete = false
        capabilityStarted.clear()
        capabilityReports.clear()
        setupConfirmed.clear()
        connected.clear()
        status.text = "Переподключение ChatGPT и Qwen…"
        chatGpt.reload()
        qwen.reload()
    }

    private fun stopTask() {
        chatGpt.evaluateJavascript("window.__aiBridgeStop && window.__aiBridgeStop()", null)
        qwen.evaluateJavascript("window.__aiBridgeStop && window.__aiBridgeStop()", null)
        taskActive = false
        status.text = "Обмен остановлен пользователем."
        addMessage("AI Bridge", "Текущая автоматическая передача остановлена. Генерацию на сайте приложение также попытается прервать.")
    }

    @Deprecated("Deprecated in Android API; retained for WebView file chooser compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != fileChooserRequest) return
        val callback = fileChooserCallback ?: return
        fileChooserCallback = null
        val uris = mutableListOf<Uri>()
        if (resultCode == RESULT_OK && data != null) {
            data.clipData?.let { clip ->
                for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri)
            }
            if (uris.isEmpty()) data.data?.let { uris.add(it) }
        }
        callback.onReceiveValue(uris.takeIf { it.isNotEmpty() }?.toTypedArray())
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        persistMessages()
    }

    override fun onDestroy() {
        fileChooserCallback?.onReceiveValue(null)
        fileChooserCallback = null
        if (isFinishing) {
            chatGpt.stopLoading(); qwen.stopLoading()
        }
        super.onDestroy()
    }
}

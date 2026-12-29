package com.nova.assistant

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

class MainActivity : Activity() {

    companion object {
        var isInForeground: Boolean = false
    }

    private lateinit var chatContainer: LinearLayout
    private lateinit var scrollView: ScrollView
    private lateinit var messageInput: EditText
    private lateinit var subtitleText: TextView
    private lateinit var groqPill: TextView
    private lateinit var micPill: TextView
    private lateinit var accessPill: TextView
    private val prefs by lazy { getSharedPreferences("nova_prefs", Context.MODE_PRIVATE) }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    private fun styleStatusPill(view: TextView, label: String, active: Boolean, activeHex: String) {
        view.text = (if (active) "● " else "○ ") + label
        view.setTextColor(Color.parseColor(if (active) activeHex else "#8F8573"))
        view.background = GradientDrawable().apply {
            setColor(Color.parseColor(if (active) "#1F190E" else "#15110A"))
            cornerRadius = dp(14).toFloat()
            setStroke(dp(1), Color.parseColor(if (active) activeHex else "#2C2416"))
        }
    }

    private fun updateLiveStatus() {
        val hasKey = NovaBrain.apiKey.trim().isNotEmpty()
        val micOn = NovaForegroundService.isRunning
        val accessOn = NovaAccessibilityService.instance != null

        if (hasKey) {
            subtitleText.text = "● Gemini Ready"
            subtitleText.setTextColor(Color.parseColor("#F5B942"))
        } else {
            subtitleText.text = "⚠ Gemini Key set karein"
            subtitleText.setTextColor(Color.parseColor("#FB923C"))
        }

        styleStatusPill(groqPill, "Gemini", hasKey, "#F5B942")
        styleStatusPill(micPill, if (micOn) "Mic On" else "Mic Off", micOn, "#34D399")
        styleStatusPill(accessPill, if (accessOn) "Access On" else "Access Off", accessOn, "#34D399")
    }

    private fun getGreeting(): String {
        return when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
            in 5..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            else -> "Good evening"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        NovaBrain.apiKey = prefs.getString("freeai_key", "") ?: ""
        NovaMemory.init(this)

        val rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0D0B07"))
            setPadding(dp(16), dp(14), dp(16), dp(12))
        }

        // 1. Sleek Video 2 Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(4), dp(2), dp(8))
        }

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val titleText = TextView(this).apply {
            text = "Nova"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#F8F3E6"))
        }

        subtitleText = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
        }

        titleCol.addView(titleText)
        titleCol.addView(subtitleText)

        val liveBtn = Button(this).apply {
            text = "⚡ Live"
            textSize = 12f
            isAllCaps = false
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#F5B942"))
            setPadding(dp(12), 0, dp(12), 0)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#17130C"))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.parseColor("#F5B942"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(36)
            ).apply {
                setMargins(0, 0, dp(8), 0)
            }
            setOnClickListener {
                if (GeminiLiveClient.isRunning()) {
                    GeminiLiveClient.stop()
                    text = "⚡ Live"
                } else {
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 100)
                        return@setOnClickListener
                    }
                    stopService(Intent(this@MainActivity, NovaForegroundService::class.java))
                    startService(Intent(this@MainActivity, FloatingOrbService::class.java))
                    GeminiLiveClient.start(NovaBrain.apiKey)
                    text = "⏹ Stop Live"
                }
            }
        }

        val startBtn = Button(this).apply {
            text = "🎙 Start"
            textSize = 12f
            isAllCaps = false
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#0D0B07"))
            setPadding(dp(14), 0, dp(14), 0)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F5B942"))
                cornerRadius = dp(18).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(36)
            ).apply {
                setMargins(0, 0, dp(8), 0)
            }
            setOnClickListener { checkPermissionsAndStartNova() }
        }

        val settingsBtn = TextView(this).apply {
            text = "⚙"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#F5B942"))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#17130C"))
                setStroke(dp(1), Color.parseColor("#3B311D"))
            }
            val size = dp(36)
            layoutParams = LinearLayout.LayoutParams(size, size)
            setOnClickListener { showSettingsDialog() }
        }

        topBar.addView(titleCol)
        topBar.addView(liveBtn)
        topBar.addView(startBtn)
        topBar.addView(settingsBtn)
        rootLayout.addView(topBar)

        // Live 3-pill Status Strip
        val statusStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START
            setPadding(0, dp(2), 0, dp(10))
        }

        fun makePill(onClick: () -> Unit): TextView {
            return TextView(this).apply {
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(10), dp(4), dp(10), dp(4))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(0, 0, dp(8), 0)
                }
                setOnClickListener { onClick() }
            }
        }

        groqPill = makePill { showSettingsDialog() }
        micPill = makePill { checkPermissionsAndStartNova() }
        accessPill = makePill { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }

        statusStrip.addView(groqPill)
        statusStrip.addView(micPill)
        statusStrip.addView(accessPill)
        rootLayout.addView(statusStrip)

        updateLiveStatus()

        // 2. Scrollable Content Area (Dashboard when empty, Chat when active)
        scrollView = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        chatContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(8))
        }
        scrollView.addView(chatContainer)
        rootLayout.addView(scrollView)

        loadSavedChat()

        NovaForegroundService.onVoiceCommandReceived = { userText, novaReply ->
            runOnUiThread {
                appendAndSaveMessage("You", userText)
                appendAndSaveMessage("Nova", novaReply)
                updateLiveStatus()
            }
        }

        NovaForegroundService.onServiceStatus = { statusMsg ->
            runOnUiThread {
                appendAndSaveMessage("Nova", statusMsg)
                updateLiveStatus()
            }
        }

        GeminiLiveClient.onStatus = { statusMsg ->
            runOnUiThread {
                appendAndSaveMessage("Nova", statusMsg)
                updateLiveStatus()
            }
        }

        // 3. Bottom Pill Input Bar (Video 2 style)
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(6), dp(6), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#17130C"))
                cornerRadius = dp(28).toFloat()
                setStroke(dp(1), Color.parseColor("#3B311D"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, dp(8), 0, 0)
            }
        }

        messageInput = EditText(this).apply {
            hint = "Chat or give a task..."
            textSize = 14f
            setTextColor(Color.parseColor("#F8F3E6"))
            setHintTextColor(Color.parseColor("#7D735F"))
            background = null
            setPadding(dp(2), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val sendBtn = TextView(this).apply {
            text = "↑"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#0D0B07"))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#F5B942"))
            }
            val size = dp(40)
            layoutParams = LinearLayout.LayoutParams(size, size)
            setOnClickListener {
                val cmd = messageInput.text.toString().trim()
                if (cmd.isNotEmpty()) {
                    messageInput.setText("")
                    appendAndSaveMessage("You", cmd)
                    runCommand(cmd)
                }
            }
        }

        inputRow.addView(messageInput)
        inputRow.addView(sendBtn)
        rootLayout.addView(inputRow)

        setContentView(rootLayout)
    }

    private fun showDashboardHome() {
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(8), dp(22), dp(8), dp(18))
        }

        // Large glowing N. badge
        val bigLogo = TextView(this).apply {
            text = "N."
            textSize = 34f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#F8F3E6"))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#17130C"))
                setStroke(dp(3), Color.parseColor("#F5B942"))
            }
            val size = dp(84)
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                setMargins(0, 0, 0, dp(16))
            }
            setOnClickListener { checkPermissionsAndStartNova() }
        }

        val greeting = TextView(this).apply {
            text = getGreeting()
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#F8F3E6"))
        }

        val sub = TextView(this).apply {
            text = "What should I take care of?"
            textSize = 14f
            setTextColor(Color.parseColor("#A89E88"))
            setPadding(0, dp(4), 0, 0)
        }

        hero.addView(bigLogo)
        hero.addView(greeting)
        hero.addView(sub)
        chatContainer.addView(hero)

        val sectionLabel = TextView(this).apply {
            text = "QUICK ACTIONS"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.08f
            setTextColor(Color.parseColor("#8F8573"))
            setPadding(dp(4), dp(8), 0, dp(8))
        }
        chatContainer.addView(sectionLabel)

        val actions = listOf(
            Triple("▶", "YouTube", "YouTube kholo"),
            Triple("⌕", "Chrome", "Chrome kholo"),
            Triple("✉", "WhatsApp", "WhatsApp kholo"),
            Triple("⚙", "Settings", "Settings kholo")
        )

        fun buildActionCard(icon: String, title: String, cmd: String): LinearLayout {
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(14), dp(14), dp(14))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#17130C"))
                    cornerRadius = dp(16).toFloat()
                    setStroke(dp(1), Color.parseColor("#2E2617"))
                }
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(dp(4), dp(4), dp(4), dp(4))
                }
                val iconView = TextView(this@MainActivity).apply {
                    text = icon
                    textSize = 18f
                    setTextColor(Color.parseColor("#F5B942"))
                }
                val titleView = TextView(this@MainActivity).apply {
                    text = title
                    textSize = 14f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.parseColor("#F8F3E6"))
                    setPadding(0, dp(6), 0, dp(2))
                }
                val descView = TextView(this@MainActivity).apply {
                    text = cmd
                    textSize = 11f
                    setTextColor(Color.parseColor("#8F8573"))
                }
                addView(iconView)
                addView(titleView)
                addView(descView)
                setOnClickListener {
                    appendAndSaveMessage("You", cmd)
                    runCommand(cmd)
                }
            }
        }

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(buildActionCard(actions[0].first, actions[0].second, actions[0].third))
        row1.addView(buildActionCard(actions[1].first, actions[1].second, actions[1].third))

        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(buildActionCard(actions[2].first, actions[2].second, actions[2].third))
        row2.addView(buildActionCard(actions[3].first, actions[3].second, actions[3].third))

        chatContainer.addView(row1)
        chatContainer.addView(row2)
    }

    private fun showSettingsDialog() {
        val dialogLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(8))
        }

        val label = TextView(this).apply {
            text = "Gemini API Key (Google AI Studio):"
            textSize = 13f
        }

        val keyBox = EditText(this).apply {
            hint = "Apni Gemini Key paste karein"
            setText(NovaBrain.apiKey)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }

        val accessButton = Button(this).apply {
            text = "⚙ Accessibility Permission Kholen"
            isAllCaps = false
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        val voiceStatusText = TextView(this).apply {
            text = "Voice Profile: ${VoiceProfile.getStatusSummary(this@MainActivity)}"
            textSize = 12f
            setPadding(0, dp(8), 0, dp(2))
        }

        val voiceEnrollBtn = Button(this).apply {
            text = "🎙 Enroll My Voice (3s)"
            isAllCaps = false
            setOnClickListener {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    Toast.makeText(this@MainActivity, "Pehle mic permission dein", Toast.LENGTH_SHORT).show()
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 100)
                    return@setOnClickListener
                }
                isEnabled = false
                text = "Listening 3s... Boliye!"
                CoroutineScope(Dispatchers.Main).launch {
                    val res = VoiceProfile.enrollVoice(this@MainActivity, 3000L)
                    isEnabled = true
                    text = "🎙 Enroll My Voice (3s)"
                    voiceStatusText.text = "Voice Profile: ${VoiceProfile.getStatusSummary(this@MainActivity)}"
                    Toast.makeText(
                        this@MainActivity,
                        res.getOrElse { it.message ?: "Error" },
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

        val waLabel = TextView(this).apply {
            text = "WhatsApp Allowed Contact Name (blank = off):"
            textSize = 12f
            setPadding(0, dp(8), 0, dp(2))
        }

        val waSenderBox = EditText(this).apply {
            hint = "Jaise: Adarsh"
            setText(prefs.getString("whatsapp_sender", "") ?: "")
        }

        val notifAccessBtn = Button(this).apply {
            text = "🔔 Notification Access (WhatsApp ke liye)"
            isAllCaps = false
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }

        val eagleLabel = TextView(this).apply {
            text = "Picovoice Eagle AccessKey (optional):"
            textSize = 12f
            setPadding(0, dp(8), 0, dp(2))
        }

        val eagleKeyBox = EditText(this).apply {
            hint = "console.picovoice.ai key paste karein"
            setText(VoiceProfile.getEagleAccessKey(this@MainActivity))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }

        val debugLogsBtn = Button(this).apply {
            text = "📋 Debug Logs Dekhein (Copy)"
            isAllCaps = false
            setOnClickListener { showDebugLogsDialog() }
        }

        val clearChatBtn = Button(this).apply {
            text = "🗑 Home / Chat & Memory Clear Karein"
            isAllCaps = false
            setOnClickListener {
                prefs.edit().remove("chat_history_json").apply()
                NovaMemory.clearAll(this@MainActivity)
                chatContainer.removeAllViews()
                showDashboardHome()
                Toast.makeText(this@MainActivity, "Chat & Memory cleared!", Toast.LENGTH_SHORT).show()
            }
        }

        dialogLayout.addView(label)
        dialogLayout.addView(keyBox)
        dialogLayout.addView(accessButton)
        dialogLayout.addView(waLabel)
        dialogLayout.addView(waSenderBox)
        dialogLayout.addView(notifAccessBtn)
        dialogLayout.addView(eagleLabel)
        dialogLayout.addView(eagleKeyBox)
        dialogLayout.addView(voiceStatusText)
        dialogLayout.addView(voiceEnrollBtn)
        dialogLayout.addView(debugLogsBtn)
        dialogLayout.addView(clearChatBtn)

        AlertDialog.Builder(this)
            .setTitle("Nova Settings")
            .setView(dialogLayout)
            .setPositiveButton("Save") { _, _ ->
                val newKey = keyBox.text.toString().trim()
                val newWaSender = waSenderBox.text.toString().trim()
                val newEagleKey = eagleKeyBox.text.toString().trim()
                prefs.edit()
                    .putString("freeai_key", newKey)
                    .putString("whatsapp_sender", newWaSender)
                    .apply()
                NovaBrain.apiKey = newKey
                VoiceProfile.setEagleAccessKey(this@MainActivity, newEagleKey)
                updateLiveStatus()
                Toast.makeText(this, "Settings Saved!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showDebugLogsDialog() {
        val logText = NovaLogger.getAll()
        val scroll = ScrollView(this).apply {
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val tv = TextView(this).apply {
            text = logText
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#E2E8F0"))
            setTextIsSelectable(true)
        }
        scroll.addView(tv)

        AlertDialog.Builder(this)
            .setTitle("📋 Nova Debug Logs")
            .setView(scroll)
            .setPositiveButton("Copy") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("NovaLogs", logText))
                Toast.makeText(this, "Logs copied!", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Clear") { _, _ ->
                NovaLogger.clear()
                Toast.makeText(this, "Logs cleared!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun runCommand(command: String) {
        val service = NovaAccessibilityService.instance
        if (service != null) {
            FloatingOrbService.updateBubble(command)
            service.executeUserGoal(command) { reply ->
                runOnUiThread {
                    appendAndSaveMessage("Nova", reply)
                    updateLiveStatus()
                }
            }
        } else {
            appendAndSaveMessage("Nova", "⚠️ Pehle upar 'Access Off' pill ya '⚙' se Accessibility Permission ON karein.")
            updateLiveStatus()
        }
    }

    private fun appendAndSaveMessage(sender: String, text: String) {
        addBubbleToUI(sender, text)
        NovaMemory.recordTurn(this, sender, text)
        val raw = prefs.getString("chat_history_json", "[]") ?: "[]"
        val arr = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
        arr.put(JSONObject().put("sender", sender).put("text", text))
        val trimmed = if (arr.length() > 100) {
            JSONArray().apply {
                for (i in (arr.length() - 100) until arr.length()) put(arr.get(i))
            }
        } else arr
        prefs.edit().putString("chat_history_json", trimmed.toString()).apply()
    }

    private fun loadSavedChat() {
        val raw = prefs.getString("chat_history_json", "") ?: ""
        if (raw.isBlank()) {
            showDashboardHome()
            return
        }
        val arr = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
        if (arr.length() == 0) {
            showDashboardHome()
            return
        }
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            addBubbleToUI(obj.optString("sender", "Nova"), obj.optString("text", ""))
        }
    }

    private fun addBubbleToUI(sender: String, text: String) {
        val isUser = sender == "You"

        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, dp(4), 0, dp(4))
            }
            gravity = if (isUser) Gravity.END else Gravity.START
        }

        val senderLabel = TextView(this).apply {
            this.text = if (isUser) "You" else "Nova"
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(if (isUser) "#F5B942" else "#A89E88"))
            setPadding(dp(8), 0, dp(8), dp(2))
        }

        val bubble = TextView(this).apply {
            this.text = text
            textSize = 14f
            setLineSpacing(dp(2).toFloat(), 1f)
            setTextColor(Color.parseColor(if (isUser) "#0D0B07" else "#F8F3E6"))
            setPadding(dp(14), dp(10), dp(14), dp(10))
            maxWidth = (resources.displayMetrics.widthPixels * 0.82f).toInt()
            background = GradientDrawable().apply {
                setColor(Color.parseColor(if (isUser) "#F5B942" else "#17130C"))
                cornerRadius = dp(18).toFloat()
                if (!isUser) setStroke(dp(1), Color.parseColor("#2E2617"))
            }
        }

        wrapper.addView(senderLabel)
        wrapper.addView(bubble)
        chatContainer.addView(wrapper)
        scrollView.post { scrollView.fullScroll(View.FOCUS_DOWN) }
    }

    private fun checkPermissionsAndStartNova() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = perms.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), 100)
            return
        }

        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Nova ke upar dikhne ki permission (Overlay) on karein", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }

        if (NovaBrain.apiKey.trim().isEmpty()) {
            appendAndSaveMessage("Nova", "⚠️ Pehle upar 'Groq' pill ya '⚙' me apni Groq API Key save karein.")
            updateLiveStatus()
            return
        }

        val voiceIntent = Intent(this, NovaForegroundService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(voiceIntent)
        } else {
            startService(voiceIntent)
        }
        startService(Intent(this, FloatingOrbService::class.java))
        updateLiveStatus()
        Toast.makeText(this, "Starting Nova...", Toast.LENGTH_SHORT).show()
    }

    override fun onResume() {
        super.onResume()
        isInForeground = true
        updateLiveStatus()
    }

    override fun onPause() {
        isInForeground = false
        super.onPause()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 100 && grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            checkPermissionsAndStartNova()
        }
    }
}

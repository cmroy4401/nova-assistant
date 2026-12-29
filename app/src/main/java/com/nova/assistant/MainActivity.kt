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
import org.json.JSONArray
import org.json.JSONObject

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
        view.setTextColor(Color.parseColor(if (active) activeHex else "#94A3B8"))
        view.background = GradientDrawable().apply {
            setColor(Color.parseColor(if (active) "#111A2E" else "#0F1322"))
            cornerRadius = dp(14).toFloat()
            setStroke(dp(1), Color.parseColor(if (active) activeHex else "#1E2642"))
        }
    }

    private fun updateLiveStatus() {
        val hasKey = NovaBrain.apiKey.trim().isNotEmpty()
        val micOn = NovaForegroundService.isRunning
        val accessOn = NovaAccessibilityService.instance != null

        if (hasKey) {
            subtitleText.text = "⚡ Groq Ready"
            subtitleText.setTextColor(Color.parseColor("#22D3EE"))
        } else {
            subtitleText.text = "⚠ Groq Key set karein"
            subtitleText.setTextColor(Color.parseColor("#FB923C"))
        }

        styleStatusPill(groqPill, "Groq", hasKey, "#22D3EE")
        styleStatusPill(micPill, if (micOn) "Mic On" else "Mic Off", micOn, "#34D399")
        styleStatusPill(accessPill, if (accessOn) "Access On" else "Access Off", accessOn, "#34D399")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        NovaBrain.apiKey = prefs.getString("freeai_key", "") ?: ""

        val rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#060810"))
            setPadding(dp(14), dp(14), dp(14), dp(12))
        }

        // 1. Layered Header Card
        val headerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0F1322"))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.parseColor("#1E2642"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, 0, 0, dp(8))
            }
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val logoBadge = TextView(this).apply {
            text = "N."
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#F8FAFC"))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#14192D"))
                setStroke(dp(2), Color.parseColor("#6366F1"))
            }
            val size = dp(42)
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                setMargins(0, 0, dp(12), 0)
            }
        }

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val titleText = TextView(this).apply {
            text = "Nova"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#F8FAFC"))
        }

        subtitleText = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
        }

        titleCol.addView(titleText)
        titleCol.addView(subtitleText)

        val settingsBtn = TextView(this).apply {
            text = "⚙"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#CBD5E1"))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#161B30"))
                setStroke(dp(1), Color.parseColor("#2A3356"))
            }
            val size = dp(38)
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                setMargins(0, 0, dp(8), 0)
            }
            setOnClickListener { showSettingsDialog() }
        }

        val startBtn = Button(this).apply {
            text = "▶ Start"
            textSize = 13f
            isAllCaps = false
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FFFFFF"))
            setPadding(dp(16), 0, dp(16), 0)
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#6366F1"), Color.parseColor("#22D3EE"))
            ).apply {
                cornerRadius = dp(20).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(38)
            )
            setOnClickListener { checkPermissionsAndStartNova() }
        }

        headerRow.addView(logoBadge)
        headerRow.addView(titleCol)
        headerRow.addView(settingsBtn)
        headerRow.addView(startBtn)

        // Live 3-pill Status Strip
        val statusStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START
            setPadding(0, dp(10), 0, 0)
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

        headerCard.addView(headerRow)
        headerCard.addView(statusStrip)
        rootLayout.addView(headerCard)

        updateLiveStatus()

        // 2. Scrollable Chat Area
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
            setPadding(dp(2), dp(6), dp(2), dp(8))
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

        // 3. Elevated Pill Input Bar
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(6), dp(6), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0F1322"))
                cornerRadius = dp(28).toFloat()
                setStroke(dp(1), Color.parseColor("#263052"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, dp(8), 0, 0)
            }
        }

        messageInput = EditText(this).apply {
            hint = "Boliye ya task likhein..."
            textSize = 14f
            setTextColor(Color.parseColor("#F8FAFC"))
            setHintTextColor(Color.parseColor("#64748B"))
            background = null
            setPadding(dp(2), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val sendBtn = TextView(this).apply {
            text = "➤"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#FFFFFF"))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#6366F1"), Color.parseColor("#22D3EE"))
            ).apply {
                shape = GradientDrawable.OVAL
            }
            val size = dp(42)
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

    private fun showWelcomeCard() {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0F1322"))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.parseColor("#1E2642"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, dp(8), 0, dp(12))
            }
        }

        val badge = TextView(this).apply {
            text = "AUTONOMOUS AI AGENT"
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#22D3EE"))
            letterSpacing = 0.08f
        }

        val heading = TextView(this).apply {
            text = "Ye chatbot nahi.\nYe phone khud chalta hai."
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#F8FAFC"))
            setPadding(0, dp(8), 0, dp(8))
        }

        val desc = TextView(this).apply {
            text = "Upar status pills real-time dikhate hain ki Groq, Mic aur Accessibility active hain ya nahi. Kisi bhi pill par tap karke setup karein."
            textSize = 13f
            setTextColor(Color.parseColor("#94A3B8"))
            setLineSpacing(dp(2).toFloat(), 1f)
        }

        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(14), 0, 0)
        }

        listOf("YouTube kholo", "Chrome search").forEach { sample ->
            val chip = TextView(this).apply {
                text = sample
                textSize = 12f
                setTextColor(Color.parseColor("#E2E8F0"))
                setPadding(dp(12), dp(7), dp(12), dp(7))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#161B30"))
                    cornerRadius = dp(16).toFloat()
                    setStroke(dp(1), Color.parseColor("#2A3356"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(0, 0, dp(8), 0)
                }
                setOnClickListener {
                    appendAndSaveMessage("You", sample)
                    runCommand(sample)
                }
            }
            chipRow.addView(chip)
        }

        card.addView(badge)
        card.addView(heading)
        card.addView(desc)
        card.addView(chipRow)
        chatContainer.addView(card)
    }

    private fun showSettingsDialog() {
        val dialogLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(8))
        }

        val label = TextView(this).apply {
            text = "Groq API Key (gsk_...):"
            textSize = 13f
        }

        val keyBox = EditText(this).apply {
            hint = "Apni Groq Key paste karein"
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

        val clearChatBtn = Button(this).apply {
            text = "🗑 Chat History Clear Karein"
            isAllCaps = false
            setOnClickListener {
                prefs.edit().remove("chat_history_json").apply()
                chatContainer.removeAllViews()
                showWelcomeCard()
                Toast.makeText(this@MainActivity, "Chat cleared!", Toast.LENGTH_SHORT).show()
            }
        }

        dialogLayout.addView(label)
        dialogLayout.addView(keyBox)
        dialogLayout.addView(accessButton)
        dialogLayout.addView(clearChatBtn)

        AlertDialog.Builder(this)
            .setTitle("Nova Settings")
            .setView(dialogLayout)
            .setPositiveButton("Save") { _, _ ->
                val newKey = keyBox.text.toString().trim()
                prefs.edit().putString("freeai_key", newKey).apply()
                NovaBrain.apiKey = newKey
                updateLiveStatus()
                Toast.makeText(this, "Groq API Key Saved!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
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
            showWelcomeCard()
            return
        }
        val arr = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
        if (arr.length() == 0) {
            showWelcomeCard()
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
            setTextColor(Color.parseColor(if (isUser) "#818CF8" else "#22D3EE"))
            setPadding(dp(8), 0, dp(8), dp(2))
        }

        val bubble = TextView(this).apply {
            this.text = text
            textSize = 14f
            setLineSpacing(dp(2).toFloat(), 1f)
            setTextColor(Color.parseColor(if (isUser) "#FFFFFF" else "#E2E8F0"))
            setPadding(dp(14), dp(10), dp(14), dp(10))
            maxWidth = (resources.displayMetrics.widthPixels * 0.82f).toInt()
            background = if (isUser) {
                GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(Color.parseColor("#4F46E5"), Color.parseColor("#3B82F6"))
                ).apply {
                    cornerRadius = dp(18).toFloat()
                }
            } else {
                GradientDrawable().apply {
                    setColor(Color.parseColor("#0F1322"))
                    cornerRadius = dp(18).toFloat()
                    setStroke(dp(1), Color.parseColor("#1E2642"))
                }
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

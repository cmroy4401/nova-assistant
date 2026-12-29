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
    private val prefs by lazy { getSharedPreferences("nova_prefs", Context.MODE_PRIVATE) }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    private fun updateProviderBadge() {
        val key = NovaBrain.apiKey.trim()
        if (key.isNotEmpty()) {
            subtitleText.text = "⚡ Groq Active"
            subtitleText.setTextColor(Color.parseColor("#22D3EE"))
        } else {
            subtitleText.text = "⚠ Groq Key set karein"
            subtitleText.setTextColor(Color.parseColor("#FB923C"))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        NovaBrain.apiKey = prefs.getString("freeai_key", "") ?: ""

        val rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#090B14"))
            setPadding(dp(16), dp(18), dp(16), dp(14))
        }

        // 1. Sleek Header (N. Monogram + Nova Title + Settings + Start Button)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(14))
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
        updateProviderBadge()

        titleCol.addView(titleText)
        titleCol.addView(subtitleText)

        val settingsBtn = TextView(this).apply {
            text = "⚙"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#CBD5E1"))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#14192D"))
                setStroke(dp(1), Color.parseColor("#262E4D"))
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

        header.addView(logoBadge)
        header.addView(titleCol)
        header.addView(settingsBtn)
        header.addView(startBtn)
        rootLayout.addView(header)

        // Subtle divider line
        val divider = View(this).apply {
            setBackgroundColor(Color.parseColor("#1E243B"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(1)
            ).apply {
                setMargins(0, 0, 0, dp(8))
            }
        }
        rootLayout.addView(divider)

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
            }
        }

        // 3. Elevated Pill Input Bar
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(6), dp(6), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#14192D"))
                cornerRadius = dp(28).toFloat()
                setStroke(dp(1), Color.parseColor("#262E4D"))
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
            setPadding(dp(4), dp(8), dp(8), dp(8))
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
                setColor(Color.parseColor("#111526"))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.parseColor("#262E4D"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, dp(10), 0, dp(12))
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
            text = "Ek command dein — Nova apps kholega, tap karega, scroll karega aur poora kaam khatam karke batayega. Pehle ⚙ se API Key aur Accessibility on karein."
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
                    setColor(Color.parseColor("#1B213B"))
                    cornerRadius = dp(16).toFloat()
                    setStroke(dp(1), Color.parseColor("#334155"))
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

    // Settings Dialog for API Key & Accessibility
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

        dialogLayout.addView(label)
        dialogLayout.addView(keyBox)
        dialogLayout.addView(accessButton)

        AlertDialog.Builder(this)
            .setTitle("Nova Settings")
            .setView(dialogLayout)
            .setPositiveButton("Save") { _, _ ->
                val newKey = keyBox.text.toString().trim()
                prefs.edit().putString("freeai_key", newKey).apply()
                NovaBrain.apiKey = newKey
                updateProviderBadge()
                Toast.makeText(this, "API Key Securely Saved!", Toast.LENGTH_SHORT).show()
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
                }
            }
        } else {
            appendAndSaveMessage("Nova", "⚠️ Pehle upar '⚙' dabakar Accessibility Permission on karein.")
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
        val bubble = TextView(this).apply {
            this.text = if (isUser) text else text
            textSize = 14f
            setTextColor(Color.parseColor(if (isUser) "#FFFFFF" else "#E2E8F0"))
            setPadding(dp(14), dp(10), dp(14), dp(10))
            maxWidth = (resources.displayMetrics.widthPixels * 0.80f).toInt()
            background = GradientDrawable().apply {
                if (isUser) {
                    setColor(Color.parseColor("#4F46E5"))
                    cornerRadius = dp(18).toFloat()
                } else {
                    setColor(Color.parseColor("#14192D"))
                    cornerRadius = dp(18).toFloat()
                    setStroke(dp(1), Color.parseColor("#262E4D"))
                }
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = if (isUser) Gravity.END else Gravity.START
                setMargins(0, dp(4), 0, dp(4))
            }
        }
        chatContainer.addView(bubble)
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

        val voiceIntent = Intent(this, NovaForegroundService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(voiceIntent)
        } else {
            startService(voiceIntent)
        }
        startService(Intent(this, FloatingOrbService::class.java))
        appendAndSaveMessage(
            "Nova",
            "Online hoon, Sir. ⚡ Groq connected hai aur main ab sun raha hoon — jab tak aap 'Stop Nova' na bolein, bina jhijhak baat kijiye ya koi bhi kaam batayein."
        )
        Toast.makeText(this, "Nova active hai — 'Hey Nova' bolein!", Toast.LENGTH_SHORT).show()
    }

    override fun onResume() {
        super.onResume()
        isInForeground = true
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

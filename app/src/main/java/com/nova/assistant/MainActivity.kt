package com.nova.assistant

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*

class MainActivity : Activity() {

    private lateinit var chatContainer: LinearLayout
    private lateinit var scrollView: ScrollView
    private lateinit var messageInput: EditText
    private val prefs by lazy { getSharedPreferences("nova_prefs", Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        NovaBrain.apiKey = prefs.getString("freeai_key", "") ?: ""

        val rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0D1030"))
            setPadding(24, 32, 24, 24)
        }

        // 1. Clean Top Header (Sirf Nova Title, Settings Gear Icon, aur Start Button)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(8, 8, 8, 20)
        }

        val titleText = TextView(this).apply {
            text = "👑 Nova"
            textSize = 24f
            setTextColor(Color.parseColor("#F5C542"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val settingsBtn = TextView(this).apply {
            text = "⚙️"
            textSize = 22f
            setPadding(20, 10, 24, 10)
            setOnClickListener { showSettingsDialog() }
        }

        val startBtn = Button(this).apply {
            text = "▶ Start Nova"
            setTextColor(Color.parseColor("#0D1030"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F5C542"))
                cornerRadius = 24f
            }
            setOnClickListener { checkPermissionsAndStartNova() }
        }

        header.addView(titleText)
        header.addView(settingsBtn)
        header.addView(startBtn)
        rootLayout.addView(header)

        // 2. Single Persistent Scrollable Chat Area
        scrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        chatContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(8, 8, 8, 8)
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

        // 3. Bottom Input Box + Paper Plane Send Arrow
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(8, 12, 8, 8)
        }

        messageInput = EditText(this).apply {
            hint = "Boliye ya type karein (optional)..."
            setTextColor(Color.WHITE)
            setHintTextColor(Color.LTGRAY)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1A1F4D"))
                cornerRadius = 40f
            }
            setPadding(32, 24, 32, 24)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val sendBtn = TextView(this).apply {
            text = "➤"
            textSize = 24f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#0D1030"))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#F5C542"))
            }
            val size = 120
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                setMargins(16, 0, 0, 0)
            }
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

    // Hidden Settings Popup for API Key & Accessibility
    private fun showSettingsDialog() {
        val dialogLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 16)
        }

        val label = TextView(this).apply {
            text = "FreeAI API Key (Hidden & Secure):"
            textSize = 14f
        }

        val keyBox = EditText(this).apply {
            hint = "Apni FreeAI Key paste karein"
            setText(NovaBrain.apiKey)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }

        val accessButton = Button(this).apply {
            text = "⚙ Accessibility Permission Kholen"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        dialogLayout.addView(label)
        dialogLayout.addView(keyBox)
        dialogLayout.addView(accessButton)

        AlertDialog.Builder(this)
            .setTitle("👑 Nova Settings")
            .setView(dialogLayout)
            .setPositiveButton("Save") { _, _ ->
                val newKey = keyBox.text.toString().trim()
                prefs.edit().putString("freeai_key", newKey).apply()
                NovaBrain.apiKey = newKey
                Toast.makeText(this, "API Key Securely Saved!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun runCommand(command: String) {
        val service = NovaAccessibilityService.instance
        if (service != null) {
            FloatingOrbService.currentBubbleText = command
            service.executeUserGoal(command) { reply ->
                FloatingOrbService.currentBubbleText = ""
                runOnUiThread {
                    appendAndSaveMessage("Nova", reply)
                }
            }
        } else {
            appendAndSaveMessage("Nova", "⚠️ Pehle upar '⚙️' दबाकर Accessibility Permission on karein.")
        }
    }

    private fun appendAndSaveMessage(sender: String, text: String) {
        addBubbleToUI(sender, text)
        val oldHistory = prefs.getString("chat_history", "") ?: ""
        val updated = "$oldHistory\n$sender:::$text"
        prefs.edit().putString("chat_history", updated).apply()
    }

    private fun loadSavedChat() {
        val history = prefs.getString("chat_history", "") ?: ""
        if (history.isBlank()) {
            addBubbleToUI("Nova", "Namaste! Main Nova hoon. Upar '⚙️' se API Key aur Accessibility set karein, fir '▶ Start Nova' dabayein.")
            return
        }
        history.split("\n").filter { it.contains(":::") }.forEach { line ->
            val parts = line.split(":::", limit = 2)
            if (parts.size == 2) addBubbleToUI(parts[0], parts[1])
        }
    }

    private fun addBubbleToUI(sender: String, text: String) {
        val isUser = sender == "You"
        val bubble = TextView(this).apply {
            this.text = if (isUser) text else "👑 $text"
            textSize = 15f
            setTextColor(if (isUser) Color.parseColor("#0D1030") else Color.WHITE)
            setPadding(28, 20, 28, 20)
            background = GradientDrawable().apply {
                setColor(if (isUser) Color.parseColor("#F5C542") else Color.parseColor("#1E245A"))
                cornerRadius = 32f
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = if (isUser) Gravity.END else Gravity.START
                setMargins(0, 8, 0, 8)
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
        Toast.makeText(this, "👑 Nova sun raha hai — 'Hey Nova' bolein!", Toast.LENGTH_SHORT).show()
    }
}

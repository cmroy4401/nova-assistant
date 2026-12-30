package com.nova.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.*
import org.json.JSONObject

class NovaAccessibilityService : AccessibilityService() {

    companion object {
        var instance: NovaAccessibilityService? = null
        var isGreyLocked: Boolean = false
        var isTaskRunning: Boolean = false
        var onStatusUpdate: ((String) -> Unit)? = null
        var onStepStatus: ((String) -> Unit)? = null
        var onGreyLockChanged: ((Boolean) -> Unit)? = null
    }

    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkgName = event?.packageName?.toString() ?: return
        val rootNode = rootInActiveWindow ?: return
        val screenSummary = extractScreenText(rootNode)

        // Rule 3: Banking / UPI khulte hi Grey Lock + Sunna band
        if (SafetyGuard.isBankingOrSensitiveScreen(pkgName, screenSummary)) {
            if (!isGreyLocked) {
                isGreyLocked = true
                isTaskRunning = false
                onGreyLockChanged?.invoke(true)
                onStatusUpdate?.invoke("🔒 Banking/UPI detected: Nova Grey Locked")
                FloatingOrbService.notifyStateChanged()
            }
            return
        } else if (isGreyLocked && pkgName != packageName && pkgName != "com.android.systemui") {
            isGreyLocked = false
            onGreyLockChanged?.invoke(false)
            onStatusUpdate?.invoke("👑 Nova Active")
            FloatingOrbService.notifyStateChanged()
        }

        // Rule 4: Koi bhi Game khulne ke baad andar control band
        if (SafetyGuard.isGameApp(this, pkgName)) {
            isTaskRunning = false
            return
        }

        // Rule 6: Ad popup aaye to auto-close
        autoCloseAdIfFound(rootNode)
    }

    override fun onInterrupt() {
        isTaskRunning = false
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        serviceScope.cancel()
    }

    /**
     * User ke command ko pura karne ke liye Autonomous Agent Loop
     */
    fun executeUserGoal(userGoal: String, onFinished: (String) -> Unit) {
        if (isGreyLocked) {
            onFinished("🔒 Banking screen par Nova lock hai.")
            return
        }

        val lowerGoal = userGoal.lowercase().trim()
        val fastPkg = when {
            lowerGoal in listOf("youtube kholo", "open youtube", "यूट्यूब खोलो", "youtube") -> "com.google.android.youtube"
            lowerGoal in listOf("chrome kholo", "google chrome kholo", "open chrome", "open google chrome", "क्रोम खोलो", "गूगल क्रोम खोलो", "chrome") -> "com.android.chrome"
            lowerGoal in listOf("whatsapp kholo", "open whatsapp", "व्हाट्सएप खोलो", "whatsapp") -> "com.whatsapp"
            lowerGoal in listOf("settings kholo", "open settings", "सेटिंग्स खोलो", "settings") -> "com.android.settings"
            lowerGoal in listOf("camera kholo", "open camera", "कैमरा खोलो", "camera") -> "com.android.camera2"
            lowerGoal in listOf("play store kholo", "open play store", "प्ले स्टोर खोलो", "play store") -> "com.android.vending"
            else -> null
        }
        if (fastPkg != null) {
            val launch = packageManager.getLaunchIntentForPackage(fastPkg)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(launch)
                val msg = "Khol diya!"
                NovaLogger.log("FAST", "Opened $fastPkg instantly")
                FloatingOrbService.showReplyCard(msg)
                onFinished(msg)
                return
            }
        }
        if (lowerGoal == "home" || lowerGoal == "home screen" || lowerGoal == "होम") {
            performGlobalAction(GLOBAL_ACTION_HOME)
            onFinished("Home screen par aa gaya.")
            return
        }
        if (lowerGoal == "back" || lowerGoal == "piche" || lowerGoal == "वापस") {
            performGlobalAction(GLOBAL_ACTION_BACK)
            onFinished("Back kar diya.")
            return
        }

        isTaskRunning = true
        FloatingOrbService.notifyStateChanged()
        serviceScope.launch {
            var stepCount = 0
            val maxSteps = 25
            var lastSpokenStatus = ""
            var lastActionSig = ""
            var repeatCount = 0
            val recentSigs = mutableListOf<String>()
            val stepHistory = mutableListOf<String>()

            while (isTaskRunning && !isGreyLocked && stepCount < maxSteps) {
                stepCount++
                var root = getBestRootNode()
                var retries = 0
                while (root == null && retries < 3 && isTaskRunning && !isGreyLocked) {
                    retries++
                    delay(600)
                    root = getBestRootNode()
                }
                val screenData = if (root != null) extractScreenElementsWithBounds(root) else "Empty screen"
                val screenshotB64 = captureScreenshotBase64()
                NovaLogger.log("SCR", "step=$stepCount app=${root?.packageName ?: "null"} chars=${screenData.length} shot=${screenshotB64?.length ?: 0}")

                val decision: JSONObject = NovaBrain.decideNextAction(userGoal, screenData, stepHistory, screenshotB64)
                val action = decision.optString("action", "DONE")
                val stepStatus = decision.optString("status", "").trim()
                NovaLogger.log("ACT", "step=$stepCount action=$action text='${decision.optString("text", "")}' pkg='${decision.optString("package", "")}' xy=(${decision.optInt("x", -1)},${decision.optInt("y", -1)})")

                val actionSig = "$action:${decision.optString("text", "")}:${decision.optString("package", "")}:${decision.optString("url", "")}"
                val prevSize = recentSigs.size
                if (prevSize >= 3 && recentSigs[prevSize - 2] == actionSig && recentSigs[prevSize - 1] == recentSigs[prevSize - 3]) {
                    NovaLogger.log("ACT", "Stopping alternating loop at step=$stepCount ($actionSig)")
                    isTaskRunning = false
                    val doneMsg = "Kaam ho gaya!"
                    FloatingOrbService.showReplyCard(doneMsg)
                    onFinished(doneMsg)
                    return@launch
                }
                recentSigs.add(actionSig)
                if (actionSig == lastActionSig) {
                    repeatCount++
                    if (repeatCount >= 2) {
                        stepHistory.add("WARNING: Same action repeated $repeatCount times. Return DONE if the goal is achieved, or try a different button.")
                    }
                } else {
                    lastActionSig = actionSig
                    repeatCount = 0
                }

                if (stepStatus.isNotEmpty() && action != "DONE" && action != "ERROR") {
                    FloatingOrbService.updateBubble(stepStatus)
                    if (stepStatus != lastSpokenStatus) {
                        lastSpokenStatus = stepStatus
                        onStepStatus?.invoke(stepStatus)
                    }
                }

                when (action) {
                    "CLICK" -> {
                        val x = decision.optInt("x", -1)
                        val y = decision.optInt("y", -1)
                        val btnText = decision.optString("text", "")
                        if (btnText.isNotEmpty() && root != null && clickNodeByText(root, btnText)) {
                            stepHistory.add("$stepCount. CLICK '$btnText'")
                        } else if (x > 0 && y > 0) {
                            performTap(x.toFloat(), y.toFloat())
                            stepHistory.add("$stepCount. CLICK ($x,$y)")
                        }
                        delay(800)
                    }
                    "TYPE" -> {
                        val textToType = decision.optString("text", "")
                        if (root != null) {
                            typeIntoFocusedOrFirstInput(root, textToType)
                            stepHistory.add("$stepCount. TYPE '$textToType'")
                        }
                        delay(600)
                    }
                    "SCROLL_DOWN" -> {
                        val dm = resources.displayMetrics
                        val cx = dm.widthPixels * 0.5f
                        performSwipe(cx, dm.heightPixels * 0.75f, cx, dm.heightPixels * 0.25f)
                        stepHistory.add("$stepCount. SCROLL_DOWN")
                        delay(700)
                    }
                    "SCROLL_UP" -> {
                        val dm = resources.displayMetrics
                        val cx = dm.widthPixels * 0.5f
                        performSwipe(cx, dm.heightPixels * 0.25f, cx, dm.heightPixels * 0.75f)
                        stepHistory.add("$stepCount. SCROLL_UP")
                        delay(700)
                    }
                    "BACK" -> {
                        performGlobalAction(GLOBAL_ACTION_BACK)
                        stepHistory.add("$stepCount. BACK")
                        delay(700)
                    }
                    "HOME" -> {
                        performGlobalAction(GLOBAL_ACTION_HOME)
                        stepHistory.add("$stepCount. HOME")
                        delay(700)
                    }
                    "OPEN_URL" -> {
                        val rawUrl = decision.optString("url", "").trim()
                        if (rawUrl.isNotEmpty()) {
                            val finalUrl = if (rawUrl.startsWith("http")) rawUrl else "https://$rawUrl"
                            try {
                                val viewIntent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(finalUrl)).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                startActivity(viewIntent)
                                stepHistory.add("$stepCount. OPEN_URL $finalUrl")
                            } catch (e: Exception) {
                                NovaLogger.log("ACT", "OPEN_URL failed: ${e.message}")
                            }
                        }
                        delay(1400)
                    }
                    "OPEN_APP" -> {
                        val pkg = decision.optString("package", "")
                        val launchIntent = packageManager.getLaunchIntentForPackage(pkg)
                        if (launchIntent != null) {
                            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            startActivity(launchIntent)
                            stepHistory.add("$stepCount. OPEN_APP $pkg")
                        }
                        delay(1400)
                    }
                    "DONE", "ERROR" -> {
                        isTaskRunning = false
                        val reply = decision.optString("reply", "Kaam pura ho gaya hai.")
                        FloatingOrbService.showReplyCard(reply)
                        onFinished(reply)
                        return@launch
                    }
                }
            }

            isTaskRunning = false
            val finalMsg = if (isGreyLocked) {
                "🔒 Banking screen par Nova lock ho gaya."
            } else {
                "Task steps complete ho gaye hain."
            }
            FloatingOrbService.showReplyCard(finalMsg)
            onFinished(finalMsg)
        }
    }

    private fun autoCloseAdIfFound(root: AccessibilityNodeInfo) {
        for (keyword in SafetyGuard.adCloseKeywords) {
            val nodes = root.findAccessibilityNodeInfosByText(keyword)
            for (node in nodes) {
                if (node.isClickable) {
                    node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    return
                }
            }
        }
    }

    private fun clickNodeByText(root: AccessibilityNodeInfo, text: String): Boolean {
        val nodes = root.findAccessibilityNodeInfosByText(text)
        for (node in nodes) {
            var current: AccessibilityNodeInfo? = node
            while (current != null) {
                if (current.isClickable) {
                    return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
                current = current.parent
            }
        }
        return false
    }

    private fun typeIntoFocusedOrFirstInput(root: AccessibilityNodeInfo, text: String) {
        val arguments = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && focused.isEditable) {
            focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
            pressImeEnter(focused)
            return
        }
        findAndFillFirstEditable(root, arguments)
    }

    private fun findAndFillFirstEditable(node: AccessibilityNodeInfo?, args: Bundle): Boolean {
        if (node == null) return false
        if (node.isEditable) {
            val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (ok) pressImeEnter(node)
            return ok
        }
        for (i in 0 until node.childCount) {
            if (findAndFillFirstEditable(node.getChild(i), args)) return true
        }
        return false
    }

    private fun pressImeEnter(node: AccessibilityNodeInfo) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
    }

    fun performTap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 100))
            .build()
        dispatchGesture(gesture, null, null)
    }

    fun performSwipe(x1: Float, y1: Float, x2: Float, y2: Float) {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 300))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun extractScreenText(root: AccessibilityNodeInfo): String {
        val sb = StringBuilder()
        traverseText(root, sb)
        return sb.toString()
    }

    private fun traverseText(node: AccessibilityNodeInfo?, sb: StringBuilder) {
        if (node == null) return
        node.text?.let { sb.append(it).append(" ") }
        for (i in 0 until node.childCount) {
            traverseText(node.getChild(i), sb)
        }
    }

    private fun getBestRootNode(): AccessibilityNodeInfo? {
        val active = rootInActiveWindow
        if (active != null && active.packageName?.toString() != packageName) {
            return active
        }
        val winList = windows ?: return active
        for (win in winList) {
            val r = win.root ?: continue
            val pkg = r.packageName?.toString() ?: continue
            if (pkg != packageName && pkg != "com.android.systemui") {
                return r
            }
        }
        return active
    }

    private fun extractScreenElementsWithBounds(root: AccessibilityNodeInfo): String {
        val sb = StringBuilder()
        val activePkg = root.packageName?.toString() ?: "unknown"
        sb.append("Active App: $activePkg\n")
        traverseElements(root, sb)
        return sb.toString().take(6000)
    }

    private fun traverseElements(node: AccessibilityNodeInfo?, sb: StringBuilder) {
        if (node == null || sb.length >= 6000) return
        val text = node.text?.toString()?.trim()
            ?: node.contentDescription?.toString()?.trim()
            ?: node.hintText?.toString()?.trim()
            ?: ""
        if (text.isNotBlank() || node.isEditable) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val safeText = text.replace("\n", " ").take(80)
            sb.append("[text=\"$safeText\", click=${node.isClickable}, edit=${node.isEditable}, x=${rect.centerX()}, y=${rect.centerY()}]\n")
        }
        for (i in 0 until node.childCount) {
            traverseElements(node.getChild(i), sb)
        }
    }

    private suspend fun captureScreenshotBase64(): String? = suspendCancellableCoroutine { cont ->
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) {
            cont.resumeWith(Result.success(null))
            return@suspendCancellableCoroutine
        }
        try {
            takeScreenshot(
                android.view.Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        try {
                            val hwBuf = screenshot.hardwareBuffer
                            val colorSpace = screenshot.colorSpace
                            val bmp = android.graphics.Bitmap.wrapHardwareBuffer(hwBuf, colorSpace)
                            val softBmp = bmp?.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                            hwBuf.close()
                            if (softBmp == null) {
                                cont.resumeWith(Result.success(null))
                                return
                            }
                            val targetW = 720
                            val targetH = (softBmp.height * (targetW.toFloat() / softBmp.width)).toInt().coerceAtLeast(1)
                            val scaled = android.graphics.Bitmap.createScaledBitmap(softBmp, targetW, targetH, true)
                            softBmp.recycle()
                            val baos = java.io.ByteArrayOutputStream()
                            scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 60, baos)
                            scaled.recycle()
                            val b64 = android.util.Base64.encodeToString(baos.toByteArray(), android.util.Base64.NO_WRAP)
                            cont.resumeWith(Result.success(b64))
                        } catch (e: Exception) {
                            NovaLogger.log("VISION", "Encode error: ${e.message}")
                            cont.resumeWith(Result.success(null))
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        NovaLogger.log("VISION", "Screenshot failed code=$errorCode")
                        cont.resumeWith(Result.success(null))
                    }
                }
            )
        } catch (e: Exception) {
            NovaLogger.log("VISION", "takeScreenshot error: ${e.message}")
            cont.resumeWith(Result.success(null))
        }
    }
}

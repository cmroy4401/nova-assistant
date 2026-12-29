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
                onStatusUpdate?.invoke("🔒 Banking/UPI detected: Nova Grey Locked")
            }
            return
        } else if (isGreyLocked && pkgName != packageName) {
            isGreyLocked = false
            onStatusUpdate?.invoke("👑 Nova Active")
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

        isTaskRunning = true
        serviceScope.launch {
            var stepCount = 0
            val maxSteps = 12

            while (isTaskRunning && stepCount < maxSteps) {
                stepCount++
                val root = rootInActiveWindow
                val screenData = if (root != null) extractScreenElementsWithBounds(root) else "Empty screen"

                val decision: JSONObject = NovaBrain.decideNextAction(userGoal, screenData)
                val action = decision.optString("action", "DONE")

                when (action) {
                    "CLICK" -> {
                        val x = decision.optInt("x", -1)
                        val y = decision.optInt("y", -1)
                        val btnText = decision.optString("text", "")
                        if (btnText.isNotEmpty() && root != null && clickNodeByText(root, btnText)) {
                            // Text se click ho gaya
                        } else if (x > 0 && y > 0) {
                            performTap(x.toFloat(), y.toFloat())
                        }
                        delay(2000)
                    }
                    "TYPE" -> {
                        val textToType = decision.optString("text", "")
                        if (root != null) {
                            typeIntoFocusedOrFirstInput(root, textToType)
                        }
                        delay(1500)
                    }
                                        "SCROLL_DOWN" -> {
                        performSwipe(500f, 1500f, 500f, 500f)
                        delay(1500)
                    }
                    "BACK" -> {
                        performGlobalAction(GLOBAL_ACTION_BACK)
                        delay(1500)
                    }

                    "OPEN_APP" -> {
                        val pkg = decision.optString("package", "")
                        val launchIntent = packageManager.getLaunchIntentForPackage(pkg)
                        if (launchIntent != null) {
                            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            startActivity(launchIntent)
                        }
                        delay(2500)
                    }
                    "DONE", "ERROR" -> {
                        isTaskRunning = false
                        val reply = decision.optString("reply", "Kaam pura ho gaya hai.")
                        onFinished(reply)
                        return@launch
                    }
                }
            }

            isTaskRunning = false
            onFinished("Task steps complete ho gaye hain.")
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
            return
        }
        findAndFillFirstEditable(root, arguments)
    }

    private fun findAndFillFirstEditable(node: AccessibilityNodeInfo?, args: Bundle): Boolean {
        if (node == null) return false
        if (node.isEditable) {
            return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }
        for (i in 0 until node.childCount) {
            if (findAndFillFirstEditable(node.getChild(i), args)) return true
        }
        return false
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

    private fun extractScreenElementsWithBounds(root: AccessibilityNodeInfo): String {
        val sb = StringBuilder()
        traverseElements(root, sb)
        return sb.toString().take(3500)
    }

    private fun traverseElements(node: AccessibilityNodeInfo?, sb: StringBuilder) {
        if (node == null) return
        val text = node.text?.toString() ?: node.contentDescription?.toString() ?: ""
        if (text.isNotBlank() || node.isClickable || node.isEditable) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            sb.append("[text=\"$text\", click=${node.isClickable}, edit=${node.isEditable}, x=${rect.centerX()}, y=${rect.centerY()}]\n")
        }
        for (i in 0 until node.childCount) {
            traverseElements(node.getChild(i), sb)
        }
    }
}

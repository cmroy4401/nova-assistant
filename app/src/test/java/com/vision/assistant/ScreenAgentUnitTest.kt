package com.vision.assistant

import android.graphics.Rect
import com.google.gson.JsonObject
import com.vision.assistant.live.GeminiLiveClient
import com.vision.assistant.tools.BlockedApps
import com.vision.assistant.tools.ScreenInspector
import com.vision.assistant.tools.ScreenVisionCapture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenAgentUnitTest {

    private fun makeElement(
        index: Int,
        label: String,
        clickable: Boolean = false,
        editable: Boolean = false,
        hasContentDesc: Boolean = false,
        centerY1000: Int = 500
    ): ScreenInspector.InspectedElement {
        return ScreenInspector.InspectedElement(
            index = index,
            role = if (editable) "input" else if (clickable) "button" else "text",
            label = label,
            flags = if (editable) "editable" else "",
            position = "mid-center",
            centerX1000 = 500,
            centerY1000 = centerY1000,
            viewIdHint = "",
            bounds = Rect(),
            isClickable = clickable,
            isLongClickable = false,
            isEditable = editable,
            isCheckable = false,
            isChecked = false,
            isEnabled = true,
            isPassword = false,
            hasContentDescription = hasContentDesc
        )
    }

    @Test
    fun prioritizeElements_keepsBottomEditableAndClickableOverTopPlainText() {
        val candidates = ArrayList<ScreenInspector.InspectedElement>()
        // Fill top 150 items with plain non-clickable text nodes
        for (i in 1..150) {
            candidates.add(makeElement(i, "Feed text $i"))
        }
        // Add critical editable search field & Search button at the end
        candidates.add(makeElement(151, "Search", clickable = true, hasContentDesc = true))
        candidates.add(makeElement(152, "Search query box", editable = true))

        val prioritized = ScreenInspector.prioritizeElements(candidates, maxCount = 140)
        assertEquals(140, prioritized.size)
        assertTrue(prioritized.any { it.label == "Search query box" && it.isEditable })
        assertTrue(prioritized.any { it.label == "Search" && it.isClickable })
        // Sequential renumbering 1..140 preserved
        assertEquals(1, prioritized.first().index)
        assertEquals(140, prioritized.last().index)
    }

    @Test
    fun hasYoutubeSearchResults_requiresNoProgressBarAndAtLeastTwoBodyResults() {
        val query = "AI technology"
        val loadingSnap = ScreenInspector.ScreenSnapshot(
            packageName = "com.google.android.youtube",
            appName = "YouTube",
            title = "YouTube",
            signature = "sig1",
            keyboardOpen = false,
            hasProgressBar = true,
            scrollableAbove = false,
            scrollableBelow = true,
            elements = listOf(
                makeElement(1, "AI technology", clickable = true, centerY1000 = 80),
                makeElement(2, "Video 1", clickable = true, centerY1000 = 350),
                makeElement(3, "Video 2", clickable = true, centerY1000 = 620)
            )
        )
        assertFalse(ScreenInspector.hasYoutubeSearchResults(loadingSnap, query))

        val readySnap = loadingSnap.copy(hasProgressBar = false)
        assertTrue(ScreenInspector.hasYoutubeSearchResults(readySnap, query))
    }

    @Test
    fun screenVisionCapture_validatesJpegMagicHeaderAndAutoAttachRules() {
        assertFalse(ScreenVisionCapture.isValidJpegBytes(null))
        assertFalse(ScreenVisionCapture.isValidJpegBytes(ByteArray(50)))
        val badHeader = ByteArray(150) { 0x00 }
        assertFalse(ScreenVisionCapture.isValidJpegBytes(badHeader))

        val validJpeg = ByteArray(256) { 0x11 }.apply {
            this[0] = 0xFF.toByte()
            this[1] = 0xD8.toByte()
            this[2] = 0xFF.toByte()
        }
        assertTrue(ScreenVisionCapture.isValidJpegBytes(validJpeg))

        val blocked = JsonObject().apply {
            addProperty("ok", false)
            addProperty("error", "blocked_app")
        }
        assertFalse(ScreenVisionCapture.shouldAutoAttachVision("inspect_screen", blocked))

        val noChangeTap = JsonObject().apply {
            addProperty("ok", true)
            addProperty("screen_changed", false)
            addProperty("element_count", 25)
        }
        assertTrue(ScreenVisionCapture.shouldAutoAttachVision("tap", noChangeTap))
    }

    @Test
    fun geminiLiveClient_buildsValidRealtimeVideoAndToolResponsePayloads() {
        val sampleJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val payload = GeminiLiveClient.buildRealtimeImagePayload(sampleJpeg)
        val rt = payload.getAsJsonObject("realtimeInput")
        val video = rt.getAsJsonObject("video")
        assertEquals("image/jpeg", video.get("mimeType").asString)
        assertTrue(video.get("data").asString.isNotBlank())

        val call = GeminiLiveClient.FunctionCallItem("id-1", "look_at_screen", JsonObject())
        val resObj = JsonObject().apply { addProperty("ok", true) }
        val tr = GeminiLiveClient.buildToolResponsesPayload(listOf(call to resObj))
        val fnList = tr.getAsJsonObject("toolResponse").getAsJsonArray("functionResponses")
        assertEquals(1, fnList.size())
        assertEquals("look_at_screen", fnList[0].asJsonObject.get("name").asString)
    }

    @Test
    fun blockedApps_protectsFinancialAndSensitiveInputs() {
        assertTrue(BlockedApps.isBlockedAppOrPackage("com.google.android.apps.nbu.paisa.user", "GPay"))
        assertTrue(BlockedApps.isSensitiveTextInput(isPasswordNode = true, nodeLabel = "Code", textToType = "1234"))
        assertFalse(BlockedApps.isBlockedAppOrPackage("com.google.android.youtube", "YouTube"))
    }
}

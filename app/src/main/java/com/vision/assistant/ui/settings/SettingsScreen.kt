package com.vision.assistant.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.vision.assistant.data.VisionMemoryStore
import com.vision.assistant.service.VisionAccessibilityService
import com.vision.assistant.ui.theme.VisionTypography
import com.vision.assistant.ui.theme.LocalVisionPalette
import com.vision.assistant.wake.VoiceProfileManager
import kotlinx.coroutines.launch

/**
 * Full-screen left-aligned monochrome settings with exactly 5 rows separated by 1 px hairlines.
 */
@Composable
fun SettingsScreen(
    maskedApiKey: String,
    maskedGithubToken: String,
    mcpDisplay: String,
    rulesDisplay: String,
    selectedVoice: String,
    wakeWordEnabled: Boolean,
    isDarkTheme: Boolean,
    onBack: () -> Unit,
    onOpenApiKey: () -> Unit,
    onOpenGithubToken: () -> Unit,
    onOpenMcpServer: () -> Unit,
    onOpenRulesUrl: () -> Unit,
    onOpenVoicePicker: () -> Unit,
    onToggleWakeWord: (Boolean) -> Unit,
    onToggleTheme: (Boolean) -> Unit,
    onOpenPhoneControlExplainer: () -> Unit,
    onOpenWorkspace: () -> Unit = {}
) {
    val palette = LocalVisionPalette.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var serviceDiag by remember {
        mutableStateOf(VisionAccessibilityService.getDiagnostics(context))
    }
    val voiceManager = remember(context) { VoiceProfileManager(context) }
    val memoryStore = remember(context) { VisionMemoryStore(context) }
    val prefs = remember(context) { com.vision.assistant.data.VisionPreferences(context) }
    val scope = rememberCoroutineScope()
    var voiceSamples by remember { mutableIntStateOf(voiceManager.sampleCount) }
    var voiceLockEnabled by remember { mutableStateOf(voiceManager.isEnabled) }
    var deepThinkingEnabled by remember { mutableStateOf(prefs.isDeepThinkingEnabled()) }
    var recordingVoice by remember { mutableStateOf(false) }
    var voiceStatus by remember { mutableStateOf("") }
    var memoryCount by remember { mutableIntStateOf(memoryStore.getAllMemories().size) }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                serviceDiag = VisionAccessibilityService.getDiagnostics(context)
                memoryCount = memoryStore.getAllMemories().size
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 12.dp)
    ) {
        SettingsTopBar(title = "settings", backLabel = "done", onBack = onBack)

        Spacer(modifier = Modifier.height(24.dp))

        HairlineDivider()

        // Row 1 - api key
        SettingsActionRow(
            label = "api key",
            value = maskedApiKey,
            onClick = onOpenApiKey
        )
        HairlineDivider()

        // Row 1b - github token
        SettingsActionRow(
            label = "github token",
            value = maskedGithubToken,
            onClick = onOpenGithubToken
        )
        HairlineDivider()

        // Row 1c - mcp server
        SettingsActionRow(
            label = "mcp server",
            value = mcpDisplay,
            onClick = onOpenMcpServer
        )
        HairlineDivider()

        // Row 1d - cloud rules url
        SettingsActionRow(
            label = "rules url",
            value = rulesDisplay,
            onClick = onOpenRulesUrl
        )
        HairlineDivider()

        // Row 2 - voice
        SettingsActionRow(
            label = "voice",
            value = selectedVoice.lowercase(),
            onClick = onOpenVoicePicker
        )
        HairlineDivider()

        // Row 3 - wake word
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { onToggleWakeWord(!wakeWordEnabled) }
                .padding(vertical = 22.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "wake word",
                style = VisionTypography.bodyLight,
                color = palette.primary
            )
            MonochromeSwitch(
                checked = wakeWordEnabled,
                onCheckedChange = onToggleWakeWord
            )
        }
        HairlineDivider()

        // Row 4 - theme
        SettingsActionRow(
            label = "theme",
            value = if (isDarkTheme) "black" else "white",
            onClick = { onToggleTheme(!isDarkTheme) }
        )
        HairlineDivider()

        // Row 5 - phone control
        SettingsActionRow(
            label = "phone control",
            value = when {
                serviceDiag.connected && serviceDiag.lastScreenshotErrorCode != null ->
                    "on · err ${serviceDiag.lastScreenshotErrorCode}"
                serviceDiag.connected -> "on"
                serviceDiag.settingEnabled -> "reconnect"
                else -> "off"
            },
            onClick = onOpenPhoneControlExplainer
        )
        HairlineDivider()

        // Row 6 - my voice lock toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    val next = !voiceLockEnabled
                    voiceLockEnabled = next
                    voiceManager.isEnabled = next
                }
                .padding(vertical = 22.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "my voice lock",
                style = VisionTypography.bodyLight,
                color = palette.primary
            )
            MonochromeSwitch(
                checked = voiceLockEnabled,
                onCheckedChange = {
                    voiceLockEnabled = it
                    voiceManager.isEnabled = it
                }
            )
        }
        HairlineDivider()

        // Row 6b - deep thinking (HIGH)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    val next = !deepThinkingEnabled
                    deepThinkingEnabled = next
                    prefs.setDeepThinkingEnabled(next)
                }
                .padding(vertical = 22.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "deep thinking · high",
                style = VisionTypography.bodyLight,
                color = palette.primary
            )
            MonochromeSwitch(
                checked = deepThinkingEnabled,
                onCheckedChange = {
                    deepThinkingEnabled = it
                    prefs.setDeepThinkingEnabled(it)
                }
            )
        }
        HairlineDivider()

        // Row 7 - record voice sample
        SettingsActionRow(
            label = if (recordingVoice) "recording... speak hey vision" else "record my voice",
            value = when {
                recordingVoice -> "2s"
                voiceStatus.isNotEmpty() -> voiceStatus
                else -> "$voiceSamples/${VoiceProfileManager.MIN_SAMPLES}"
            },
            onClick = {
                if (!recordingVoice) {
                    recordingVoice = true
                    voiceStatus = ""
                    scope.launch {
                        val ok = voiceManager.recordAndEnrollSample()
                        voiceSamples = voiceManager.sampleCount
                        voiceLockEnabled = voiceManager.isEnabled
                        voiceStatus = if (ok) "saved ($voiceSamples)" else "retry"
                        recordingVoice = false
                    }
                }
            }
        )
        if (voiceSamples > 0) {
            HairlineDivider()
            SettingsActionRow(
                label = "reset voice profile",
                value = "clear",
                onClick = {
                    voiceManager.reset()
                    voiceSamples = 0
                    voiceLockEnabled = false
                    voiceStatus = "cleared"
                }
            )
        }
        HairlineDivider()

        // Row 7b - workspace dashboard
        SettingsActionRow(
            label = "workspace",
            value = "memory · projects · routines",
            onClick = onOpenWorkspace
        )
        HairlineDivider()

        // Row 8 - persistent memory
        SettingsActionRow(
            label = "vision memory",
            value = if (memoryCount == 0) "empty" else "$memoryCount saved (clear)",
            onClick = {
                if (memoryCount > 0) {
                    memoryStore.clear()
                    memoryCount = 0
                }
            }
        )
        HairlineDivider()

        // Row 9 - clear chat history
        val chatController = remember(context) { com.vision.assistant.service.VisionController.getInstance(context) }
        var chatCount by remember { mutableIntStateOf(chatController.chatBubbles.value.size) }
        SettingsActionRow(
            label = "clear chat",
            value = if (chatCount == 0) "empty" else "$chatCount msgs (clear)",
            onClick = {
                if (chatCount > 0) {
                    chatController.clearChatHistory()
                    chatCount = 0
                }
            }
        )
        HairlineDivider()

        // Row 10 - floating mini orb overlay
        val overlayPrefs = remember(context) {
            context.getSharedPreferences("vision_floating_orb", android.content.Context.MODE_PRIVATE)
        }
        var floatingOrbOn by remember { mutableStateOf(overlayPrefs.getBoolean("enabled", false)) }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    val next = !floatingOrbOn
                    if (next && !android.provider.Settings.canDrawOverlays(context)) {
                        val intent = android.content.Intent(
                            android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            android.net.Uri.parse("package:${context.packageName}")
                        )
                        runCatching { context.startActivity(intent) }
                    } else {
                        floatingOrbOn = next
                        overlayPrefs.edit().putBoolean("enabled", next).apply()
                        if (next) {
                            com.vision.assistant.service.FloatingOrbService.start(context)
                        } else {
                            com.vision.assistant.service.FloatingOrbService.stop(context)
                        }
                    }
                }
                .padding(vertical = 22.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "floating orb",
                style = VisionTypography.bodyLight,
                color = palette.primary
            )
            MonochromeSwitch(
                checked = floatingOrbOn,
                onCheckedChange = { next ->
                    if (next && !android.provider.Settings.canDrawOverlays(context)) {
                        val intent = android.content.Intent(
                            android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            android.net.Uri.parse("package:${context.packageName}")
                        )
                        runCatching { context.startActivity(intent) }
                    } else {
                        floatingOrbOn = next
                        overlayPrefs.edit().putBoolean("enabled", next).apply()
                        if (next) {
                            com.vision.assistant.service.FloatingOrbService.start(context)
                        } else {
                            com.vision.assistant.service.FloatingOrbService.stop(context)
                        }
                    }
                }
            )
        }
        HairlineDivider()
    }
}

@Composable
private fun SettingsActionRow(
    label: String,
    value: String,
    onClick: () -> Unit
) {
    val palette = LocalVisionPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(vertical = 22.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = VisionTypography.bodyLight,
            color = palette.primary
        )
        Text(
            text = value,
            style = VisionTypography.statusMono,
            color = palette.secondary
        )
    }
}

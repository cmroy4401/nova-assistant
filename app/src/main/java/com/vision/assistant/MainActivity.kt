package com.vision.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.vision.assistant.service.VisionController
import com.vision.assistant.ui.home.HomeScreen
import com.vision.assistant.ui.settings.AccessibilityExplainerView
import com.vision.assistant.ui.settings.ApiKeyEntryView
import com.vision.assistant.ui.settings.SettingsScreen
import com.vision.assistant.ui.settings.VoicePickerScreen
import com.vision.assistant.ui.theme.VisionTheme
import com.vision.assistant.ui.theme.VisionTypography
import com.vision.assistant.ui.theme.LocalVisionPalette

class MainActivity : ComponentActivity() {

    private enum class Route {
        HOME,
        SETTINGS,
        WORKSPACE,
        API_KEY,
        GITHUB_TOKEN,
        MCP_SERVER,
        RULES_URL,
        VOICE_PICKER,
        ACCESSIBILITY_EXPLAINER
    }

    private lateinit var controller: VisionController
    private var showBatteryPrompt by mutableStateOf(false)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        controller.syncWakeWordServiceState()
        maybeShowBatteryPrompt()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = VisionController.getInstance(applicationContext)
        requestStartupPermissions()

        setContent {
            val isDark by controller.prefs.isDarkThemeFlow.collectAsState()
            val orbState by controller.orbState.collectAsState()
            val audioLevel by controller.audioLevel.collectAsState()
            val hasApiKey by controller.prefs.hasApiKeyFlow.collectAsState()
            val maskedKey by controller.prefs.maskedApiKeyFlow.collectAsState()
            val maskedGithubToken by controller.prefs.maskedGithubTokenFlow.collectAsState()
            val mcpDisplay by controller.prefs.mcpDisplayFlow.collectAsState()
            val rulesDisplay by controller.prefs.rulesDisplayFlow.collectAsState()
            val selectedVoice by controller.prefs.voiceFlow.collectAsState()
            val wakeWordEnabled by controller.prefs.wakeWordEnabledFlow.collectAsState()
            val transientError by controller.transientError.collectAsState()

            var route by remember { mutableStateOf(Route.HOME) }
            var workspaceReturnRoute by remember { mutableStateOf(Route.SETTINGS) }

            BackHandler(enabled = route != Route.HOME) {
                route = when (route) {
                    Route.WORKSPACE -> workspaceReturnRoute
                    Route.API_KEY, Route.GITHUB_TOKEN, Route.MCP_SERVER, Route.RULES_URL,
                    Route.VOICE_PICKER, Route.ACCESSIBILITY_EXPLAINER -> Route.SETTINGS
                    Route.SETTINGS -> Route.HOME
                    Route.HOME -> Route.HOME
                }
            }

            VisionTheme(isDark = isDark) {
                Box(modifier = Modifier.fillMaxSize()) {
                    AnimatedContent(
                        targetState = route,
                        transitionSpec = {
                            fadeIn(animationSpec = tween(220)) togetherWith
                                fadeOut(animationSpec = tween(180))
                        },
                        label = "vision_nav"
                    ) { currentRoute ->
                        when (currentRoute) {
                            Route.HOME -> HomeScreen(
                                orbState = orbState,
                                audioLevel = audioLevel,
                                hasApiKey = hasApiKey,
                                transientError = transientError,
                                onOrbTap = { controller.toggleManualSession() },
                                onOpenSettings = { route = Route.SETTINGS },
                                onOpenDashboard = {
                                    workspaceReturnRoute = Route.HOME
                                    route = Route.WORKSPACE
                                }
                            )

                            Route.SETTINGS -> SettingsScreen(
                                maskedApiKey = maskedKey,
                                maskedGithubToken = maskedGithubToken,
                                mcpDisplay = mcpDisplay,
                                rulesDisplay = rulesDisplay,
                                selectedVoice = selectedVoice,
                                wakeWordEnabled = wakeWordEnabled,
                                isDarkTheme = isDark,
                                onBack = { route = Route.HOME },
                                onOpenApiKey = { route = Route.API_KEY },
                                onOpenGithubToken = { route = Route.GITHUB_TOKEN },
                                onOpenMcpServer = { route = Route.MCP_SERVER },
                                onOpenRulesUrl = { route = Route.RULES_URL },
                                onOpenVoicePicker = { route = Route.VOICE_PICKER },
                                onToggleWakeWord = { enabled ->
                                    controller.prefs.setWakeWordEnabled(enabled)
                                    controller.syncWakeWordServiceState()
                                },
                                onToggleTheme = { dark ->
                                    controller.prefs.setDarkTheme(dark)
                                },
                                onOpenPhoneControlExplainer = {
                                    route = Route.ACCESSIBILITY_EXPLAINER
                                },
                                onOpenWorkspace = {
                                    workspaceReturnRoute = Route.SETTINGS
                                    route = Route.WORKSPACE
                                }
                            )

                            Route.WORKSPACE -> com.vision.assistant.ui.settings.WorkspaceDashboardView(
                                onBack = { route = workspaceReturnRoute }
                            )

                            Route.API_KEY -> ApiKeyEntryView(
                                initialKey = controller.prefs.getApiKey().orEmpty(),
                                onSave = { key ->
                                    controller.prefs.setApiKey(key)
                                    route = Route.SETTINGS
                                },
                                onClear = {
                                    controller.prefs.clearApiKey()
                                },
                                onCancel = { route = Route.SETTINGS }
                            )

                            Route.GITHUB_TOKEN -> ApiKeyEntryView(
                                initialKey = controller.prefs.getGithubToken().orEmpty(),
                                title = "github token",
                                placeholder = "paste github pat (repo scope)",
                                onTest = { token ->
                                    val user = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        com.vision.assistant.tools.GitHubAgentTools.testTokenSync(token)
                                    }
                                    if (!user.isNullOrBlank()) "ok (@$user)" else "failed"
                                },
                                onSave = { token ->
                                    controller.prefs.setGithubToken(token)
                                    route = Route.SETTINGS
                                },
                                onClear = {
                                    controller.prefs.clearGithubToken()
                                },
                                onCancel = { route = Route.SETTINGS }
                            )

                            Route.MCP_SERVER -> ApiKeyEntryView(
                                initialKey = controller.prefs.getMcpServerUrl().orEmpty(),
                                title = "mcp server",
                                subtitle = "enter https://host/mcp or url|bearer_token",
                                placeholder = "https://your-server/mcp",
                                maskInput = false,
                                onTest = { raw ->
                                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        com.vision.assistant.tools.SmartBrainAndMcpTools.testMcpUrlSync(raw)
                                    }
                                },
                                onSave = { raw ->
                                    controller.prefs.setMcpServerUrl(raw)
                                    route = Route.SETTINGS
                                },
                                onClear = {
                                    controller.prefs.clearMcpServerUrl()
                                },
                                onCancel = { route = Route.SETTINGS }
                            )

                            Route.RULES_URL -> ApiKeyEntryView(
                                initialKey = controller.prefs.getCloudRulesUrl().orEmpty(),
                                title = "rules url",
                                subtitle = "raw gist/markdown url synced live into vision's rules.",
                                placeholder = "https://gist.githubusercontent.com/.../raw",
                                maskInput = false,
                                onTest = { raw ->
                                    val body = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        com.vision.assistant.tools.SmartBrainAndMcpTools.fetchRulesSync(raw)
                                    }
                                    if (!body.isNullOrBlank()) {
                                        controller.prefs.setCachedCloudRules(body)
                                        "ok (${body.length} chars)"
                                    } else {
                                        "failed"
                                    }
                                },
                                onSave = { raw ->
                                    controller.prefs.setCloudRulesUrl(raw)
                                    route = Route.SETTINGS
                                },
                                onClear = {
                                    controller.prefs.clearCloudRulesUrl()
                                },
                                onCancel = { route = Route.SETTINGS }
                            )

                            Route.VOICE_PICKER -> VoicePickerScreen(
                                prefs = controller.prefs,
                                selectedVoice = selectedVoice,
                                onSelectVoice = { voice -> controller.prefs.setVoice(voice) },
                                onBack = { route = Route.SETTINGS }
                            )

                            Route.ACCESSIBILITY_EXPLAINER -> AccessibilityExplainerView(
                                onBack = { route = Route.SETTINGS }
                            )
                        }
                    }

                    if (showBatteryPrompt) {
                        BatteryExemptionOverlay(
                            onAllow = {
                                controller.prefs.markBatteryPromptShown()
                                showBatteryPrompt = false
                                openBatteryExemptionSettings()
                            },
                            onDismiss = {
                                controller.prefs.markBatteryPromptShown()
                                showBatteryPrompt = false
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        controller.syncWakeWordServiceState()
        val orbEnabled = getSharedPreferences("vision_floating_orb", Context.MODE_PRIVATE)
            .getBoolean("enabled", false)
        if (orbEnabled && android.provider.Settings.canDrawOverlays(this)) {
            com.vision.assistant.service.FloatingOrbService.start(this)
        }
    }

    override fun onDestroy() {
        com.vision.assistant.service.FloatingOrbService.stop(this)
        super.onDestroy()
    }

    private fun requestStartupPermissions() {
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            controller.syncWakeWordServiceState()
            maybeShowBatteryPrompt()
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun maybeShowBatteryPrompt() {
        if (!controller.prefs.isWakeWordEnabled() || controller.prefs.hasShownBatteryPrompt()) {
            return
        }
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            showBatteryPrompt = true
        } else {
            controller.prefs.markBatteryPromptShown()
        }
    }

    @SuppressLint("BatteryLife")
    private fun openBatteryExemptionSettings() {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:$packageName")
        }
        runCatching { startActivity(intent) }.onFailure {
            runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }
}

@Composable
private fun BatteryExemptionOverlay(
    onAllow: () -> Unit,
    onDismiss: () -> Unit
) {
    val palette = LocalVisionPalette.current
    val onePx = with(LocalDensity.current) { 1.toDp() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background.copy(alpha = 0.88f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.background)
                .border(onePx, palette.divider)
                .padding(22.dp)
        ) {
            Text(
                text = "background wake word",
                style = VisionTypography.statusMono,
                color = palette.primary
            )
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "Allow unrestricted battery use so Vision can keep listening for \"hey vision\" when the screen is off.",
                style = VisionTypography.bodyLight,
                color = palette.secondary
            )
            Spacer(modifier = Modifier.height(22.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                Text(
                    text = "later",
                    style = VisionTypography.statusMono,
                    color = palette.secondary,
                    modifier = Modifier
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onDismiss
                        )
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                )
                Text(
                    text = "allow",
                    style = VisionTypography.statusMono,
                    color = palette.primary,
                    modifier = Modifier
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onAllow
                        )
                        .padding(start = 12.dp, top = 6.dp, bottom = 6.dp)
                )
            }
        }
    }
}

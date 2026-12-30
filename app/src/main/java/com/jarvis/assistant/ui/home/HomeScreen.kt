package com.jarvis.assistant.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.service.JarvisController
import com.jarvis.assistant.ui.orb.JarvisOrb
import com.jarvis.assistant.ui.orb.OrbState
import com.jarvis.assistant.ui.orb.hudAccentColor
import com.jarvis.assistant.ui.theme.JarvisTypography

/**
 * Screenshot & 3s video inspired Home screen:
 * Top pill bar (NOVA + TOOLS), centered multi-color HUD Reactor Orb,
 * compact status line, and circular TALK button.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    orbState: OrbState,
    audioLevel: Float,
    hasApiKey: Boolean,
    transientError: String?,
    onOrbTap: () -> Unit,
    onOpenSettings: () -> Unit
) {
    var debugVisible by remember { mutableStateOf(false) }
    var showChatHistory by remember { mutableStateOf(false) }
    var debugState by remember { mutableStateOf<OrbState?>(null) }
    var debugAudio by remember { mutableFloatStateOf(0.4f) }
    var pulseEnabled by remember { mutableStateOf(true) }
    var elapsedTime by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(Unit) {
        var lastNanos = 0L
        while (true) {
            withFrameNanos { nanos ->
                if (lastNanos == 0L) {
                    lastNanos = nanos
                    return@withFrameNanos
                }
                val dt = ((nanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                lastNanos = nanos
                elapsedTime += dt
            }
        }
    }

    val accent = hudAccentColor(elapsedTime)
    val effectiveState = debugState ?: orbState
    val effectiveAudio = if (debugState != null) debugAudio else audioLevel

    val statusText = when {
        !transientError.isNullOrBlank() -> transientError
        debugState != null -> effectiveState.statusLabel()
        !hasApiKey -> "add your api key in tools"
        else -> effectiveState.statusLabel()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF040811),
                        Color(0xFF07101C),
                        Color(0xFF040811)
                    )
                )
            )
            .safeDrawingPadding()
            .padding(horizontal = 20.dp, vertical = 16.dp)
    ) {
        // 1. Clean Top Bar Pill: NOVA + TOOLS
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .clip(RoundedCornerShape(28.dp))
                .background(Color(0xFF0E1726).copy(alpha = 0.85f))
                .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(28.dp))
                .padding(start = 20.dp, end = 8.dp, top = 7.dp, bottom = 7.dp)
        ) {
            Text(
                text = "NOVA",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 2.sp,
                color = accent
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xFF162436))
                        .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(20.dp))
                        .clickable { showChatHistory = true }
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = "CHAT",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.4.sp,
                        color = accent
                    )
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(accent.copy(alpha = 0.92f))
                        .clickable(onClick = onOpenSettings)
                        .padding(horizontal = 18.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = "TOOLS",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.4.sp,
                        color = Color(0xFF040811)
                    )
                }
            }
        }

        // 1b. Screenshot-style live chat bubbles (hidden automatically in STANDBY)
        val chatContext = LocalContext.current
        val chatController = remember(chatContext) { JarvisController.getInstance(chatContext) }
        val bubbles by chatController.chatBubbles.collectAsState()
        if (effectiveState != OrbState.STANDBY && bubbles.isNotEmpty()) {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(top = 74.dp, start = 16.dp, end = 16.dp)
            ) {
                bubbles.takeLast(2).forEach { bubble ->
                    Row(
                        horizontalArrangement = if (bubble.isUser) Arrangement.End else Arrangement.Start,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(22.dp))
                                .background(
                                    if (bubble.isUser) Color(0xCC223644) else Color(0xCC332B24)
                                )
                                .border(
                                    1.dp,
                                    if (bubble.isUser) accent.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.16f),
                                    RoundedCornerShape(22.dp)
                                )
                                .padding(horizontal = 18.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = bubble.text,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color.White,
                                maxLines = 2
                            )
                        }
                    }
                }
            }
        }

        // 2. Centered HUD Reactor Orb + status line
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.align(Alignment.Center)
        ) {
            JarvisOrb(
                state = effectiveState,
                audioLevel = effectiveAudio,
                pulseEnabled = pulseEnabled,
                accentOverride = accent,
                onClick = onOrbTap
            )

            Spacer(modifier = Modifier.height(18.dp))

            Text(
                text = statusText,
                style = JarvisTypography.statusMono,
                color = if (!transientError.isNullOrBlank() || !hasApiKey) {
                    Color.White
                } else {
                    accent.copy(alpha = 0.85f)
                },
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                        onLongClick = {
                            debugVisible = !debugVisible
                            if (!debugVisible) debugState = null
                        }
                    )
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }

        // 3. Bottom circular TALK button (or hidden debug row)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(bottom = 18.dp)
        ) {
            if (debugVisible) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OrbState.entries.forEach { stateOption ->
                        val selected = effectiveState == stateOption
                        Text(
                            text = stateOption.statusLabel(),
                            style = JarvisTypography.statusMono,
                            color = if (selected) accent else Color(0xFF808080),
                            modifier = Modifier
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) {
                                    debugState = if (debugState == stateOption) null else stateOption
                                }
                                .padding(vertical = 4.dp)
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp)
                ) {
                    Slider(
                        value = debugAudio,
                        onValueChange = { debugAudio = it },
                        colors = SliderDefaults.colors(
                            thumbColor = accent,
                            activeTrackColor = accent,
                            inactiveTrackColor = Color(0xFF262626)
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = if (pulseEnabled) "pulse:on" else "pulse:off",
                        style = JarvisTypography.statusMono,
                        color = Color.White,
                        modifier = Modifier
                            .clickable { pulseEnabled = !pulseEnabled }
                            .padding(start = 10.dp)
                    )
                }
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(84.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                accent.copy(alpha = 0.95f),
                                accent.copy(alpha = 0.65f)
                            )
                        )
                    )
                    .border(2.dp, Color.White.copy(alpha = 0.4f), CircleShape)
                    .clickable(onClick = onOrbTap)
            ) {
                Text(
                    text = if (effectiveState == OrbState.STANDBY) "TALK" else "STOP",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.6.sp,
                    color = Color(0xFF040811)
                )
            }
        }

        // 4. Full scrollable Chat History overlay (opened via CHAT button)
        if (showChatHistory) {
            var copied by remember { mutableStateOf(false) }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xF5070B12))
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "CHAT HISTORY",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.6.sp,
                        color = accent
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color(0xFF162436))
                                .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                                .clickable {
                                    val text = com.jarvis.assistant.data.ChatHistoryStore(chatContext).formatForCopy()
                                    val cm = chatContext.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                    cm.setPrimaryClip(android.content.ClipData.newPlainText("Nova Chat", text))
                                    copied = true
                                }
                                .padding(horizontal = 14.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = if (copied) "COPIED" else "COPY",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = accent
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color(0xFF3A1E24))
                                .border(1.dp, Color(0xFFFF6B7A).copy(alpha = 0.55f), RoundedCornerShape(16.dp))
                                .clickable {
                                    chatController.clearChatHistory()
                                    copied = false
                                }
                                .padding(horizontal = 14.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "CLEAR",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFFF8A96)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(accent.copy(alpha = 0.9f))
                                .clickable { showChatHistory = false }
                                .padding(horizontal = 14.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "BACK",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF040811)
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
                if (bubbles.isEmpty()) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        Text(
                            text = "no chat yet — talk to nova",
                            style = JarvisTypography.statusMono,
                            color = Color(0xFF808080)
                        )
                    }
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(bubbles) { msg ->
                            Row(
                                horizontalArrangement = if (msg.isUser) Arrangement.End else Arrangement.Start,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(if (msg.isUser) Color(0xFF223644) else Color(0xFF332B24))
                                        .border(
                                            1.dp,
                                            if (msg.isUser) accent.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.14f),
                                            RoundedCornerShape(18.dp)
                                        )
                                        .padding(horizontal = 14.dp, vertical = 10.dp)
                                ) {
                                    Text(
                                        text = msg.text,
                                        fontSize = 14.sp,
                                        color = Color.White
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

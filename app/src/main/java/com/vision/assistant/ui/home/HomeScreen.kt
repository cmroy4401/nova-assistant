package com.vision.assistant.ui.home

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vision.assistant.service.VisionController
import com.vision.assistant.ui.orb.VisionOrb
import com.vision.assistant.ui.orb.OrbState
import com.vision.assistant.ui.orb.hudAccentColor
import com.vision.assistant.ui.theme.VisionTypography

/**
 * Screenshot & 3s video inspired Home screen:
 * Top pill bar (VISION + CHAT + TOOLS), centered multi-color HUD Reactor Orb,
 * compact status line, circular TALK button, and Chat overlay with text input + 100MB file attachments.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    orbState: OrbState,
    audioLevel: Float,
    hasApiKey: Boolean,
    transientError: String?,
    onOrbTap: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenDashboard: () -> Unit = {}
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
        // 1. Clean Top Bar Pill: VISION + TOOLS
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
                text = "VISION",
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
        val chatController = remember(chatContext) { VisionController.getInstance(chatContext) }
        val bubbles by chatController.chatBubbles.collectAsState()
        val activeAttachment by chatController.activeAttachment.collectAsState()
        val chatBusy by chatController.chatBusy.collectAsState()
        val attachmentStatus by chatController.attachmentStatus.collectAsState()
        val filePickerLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                runCatching {
                    chatContext.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                chatController.attachChatFile(uri)
            }
        }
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
            VisionOrb(
                state = effectiveState,
                audioLevel = effectiveAudio,
                pulseEnabled = pulseEnabled,
                accentOverride = accent,
                onClick = onOrbTap
            )

            Spacer(modifier = Modifier.height(18.dp))

            Text(
                text = statusText,
                style = VisionTypography.statusMono,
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
                            style = VisionTypography.statusMono,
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
                        style = VisionTypography.statusMono,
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

        // 4. Full scrollable Interactive Chat overlay (Text + 100MB File/Photo/Video + History)
        if (showChatHistory) {
            var copied by remember { mutableStateOf(false) }
            var draftText by remember { mutableStateOf("") }
            val listState = rememberLazyListState()

            LaunchedEffect(bubbles.size) {
                if (bubbles.isNotEmpty()) {
                    listState.animateScrollToItem(bubbles.lastIndex)
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xF5070B12))
                    .imePadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "CHAT",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.6.sp,
                        color = accent
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color(0xFF162436))
                                .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                                .clickable {
                                    showChatHistory = false
                                    onOpenDashboard()
                                }
                                .padding(horizontal = 11.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "DASH",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = accent
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color(0xFF162436))
                                .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                                .clickable {
                                    val text = com.vision.assistant.data.ChatHistoryStore(chatContext).formatForCopy()
                                    val cm = chatContext.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                    cm.setPrimaryClip(android.content.ClipData.newPlainText("Vision Chat", text))
                                    copied = true
                                }
                                .padding(horizontal = 11.dp, vertical = 6.dp)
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
                                .padding(horizontal = 11.dp, vertical = 6.dp)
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
                                .padding(horizontal = 12.dp, vertical = 6.dp)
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
                Spacer(modifier = Modifier.height(12.dp))

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    if (bubbles.isEmpty()) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.fillMaxSize()
                        ) {
                            Text(
                                text = "type, talk, or attach any file / video / photo (max 100MB)",
                                style = VisionTypography.statusMono,
                                color = Color(0xFF808080),
                                textAlign = TextAlign.Center
                            )
                        }
                    } else {
                        LazyColumn(
                            state = listState,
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

                // Active attachment banner (if any file/photo/video is attached or uploading)
                val statusBanner = attachmentStatus
                if (activeAttachment != null || !statusBanner.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF132030))
                            .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = activeAttachment?.let {
                                "${it.categoryLabel()}: ${it.name} (${it.formattedSize()})"
                            } ?: statusBanner.orEmpty(),
                            fontSize = 12.sp,
                            color = accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (activeAttachment != null) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "✕",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFFF8A96),
                                modifier = Modifier
                                    .clickable { chatController.clearChatAttachment() }
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Bottom Chat Bar: [+ File] + [Text Input] + [SEND]
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF162436))
                            .border(1.dp, accent.copy(alpha = 0.55f), CircleShape)
                            .clickable(enabled = !chatBusy) {
                                filePickerLauncher.launch(arrayOf("*/*"))
                            }
                    ) {
                        Text(
                            text = "+",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = accent
                        )
                    }

                    Box(
                        contentAlignment = Alignment.CenterStart,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(22.dp))
                            .background(Color(0xFF101926))
                            .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(22.dp))
                            .padding(horizontal = 14.dp, vertical = 11.dp)
                    ) {
                        if (draftText.isEmpty()) {
                            Text(
                                text = if (activeAttachment != null) "Ask about attached file..." else "Type message or attach file...",
                                fontSize = 13.sp,
                                color = Color(0xFF7B8B9E),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        BasicTextField(
                            value = draftText,
                            onValueChange = { draftText = it },
                            textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
                            cursorBrush = SolidColor(accent),
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .clip(RoundedCornerShape(22.dp))
                            .background(
                                if (chatBusy) Color(0xFF283546) else accent.copy(alpha = 0.92f)
                            )
                            .clickable(enabled = !chatBusy && (draftText.isNotBlank() || activeAttachment != null)) {
                                val msg = draftText
                                draftText = ""
                                chatController.sendChatMessage(msg)
                            }
                            .padding(horizontal = 16.dp, vertical = 11.dp)
                    ) {
                        Text(
                            text = if (chatBusy) "..." else "SEND",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (chatBusy) Color.White else Color(0xFF040811)
                        )
                    }
                }
            }
        }
    }
}

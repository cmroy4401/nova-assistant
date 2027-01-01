package com.vision.assistant.ui.settings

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
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.vision.assistant.data.VisionMemoryStore
import com.vision.assistant.data.VisionRoutineStore
import com.vision.assistant.service.VisionController
import com.vision.assistant.tools.CodeWorkspaceTools
import com.vision.assistant.ui.theme.VisionTypography
import com.vision.assistant.ui.theme.LocalVisionPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Feature 4: Visual Dashboard UI to view, add, edit, run, preview, or delete
 * Vision Memories, Code/Web Projects, and Multi-Step Routines.
 */
@Composable
fun WorkspaceDashboardView(onBack: () -> Unit) {
    val palette = LocalVisionPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val onePx = with(LocalDensity.current) { 1.toDp() }

    val memoryStore = remember(context) { VisionMemoryStore(context) }
    val workspaceTools = remember(context) { CodeWorkspaceTools(context) }
    val routineStore = remember(context) { VisionRoutineStore(context) }
    val controller = remember(context) { VisionController.getInstance(context) }

    var selectedTab by remember { mutableIntStateOf(0) } // 0 = memory, 1 = projects, 2 = routines
    var statusMsg by remember { mutableStateOf<String?>(null) }

    var memories by remember { mutableStateOf(memoryStore.getAllMemories()) }
    var projects by remember { mutableStateOf(workspaceTools.listProjectSummaries()) }
    var routines by remember { mutableStateOf(routineStore.listAll()) }

    var memKeyDraft by remember { mutableStateOf("") }
    var memValDraft by remember { mutableStateOf("") }

    var routineNameDraft by remember { mutableStateOf("") }
    var routineDescDraft by remember { mutableStateOf("") }

    fun refreshAll() {
        memories = memoryStore.getAllMemories()
        projects = workspaceTools.listProjectSummaries()
        routines = routineStore.listAll()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .safeDrawingPadding()
            .padding(horizontal = 24.dp, vertical = 12.dp)
    ) {
        SettingsTopBar(title = "workspace", backLabel = "done", onBack = onBack)

        Row(
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
        ) {
            listOf("memory (${memories.size})", "projects (${projects.size})", "routines (${routines.size})").forEachIndexed { idx, label ->
                val active = selectedTab == idx
                Text(
                    text = label,
                    style = VisionTypography.statusMono,
                    color = if (active) palette.primary else palette.secondary,
                    modifier = Modifier
                        .border(
                            onePx,
                            if (active) palette.primary else palette.divider
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            selectedTab = idx
                            statusMsg = null
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }

        if (!statusMsg.isNullOrBlank()) {
            Text(
                text = statusMsg.orEmpty(),
                style = VisionTypography.statusMono,
                color = palette.primary,
                modifier = Modifier.padding(bottom = 8.dp)
            )
        }

        HairlineDivider()

        when (selectedTab) {
            0 -> {
                // Memory Add/Edit form
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                    DashInputBox(
                        value = memKeyDraft,
                        placeholder = "key (e.g. favourite_site)",
                        onValueChange = { memKeyDraft = it }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    DashInputBox(
                        value = memValDraft,
                        placeholder = "value / rule to remember",
                        onValueChange = { memValDraft = it }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        DashAction("save memory", palette.primary) {
                            if (memKeyDraft.isNotBlank() && memValDraft.isNotBlank()) {
                                val saved = memoryStore.saveMemory(memKeyDraft, memValDraft)
                                if (saved) {
                                    memKeyDraft = ""
                                    memValDraft = ""
                                    refreshAll()
                                    statusMsg = "saved memory"
                                } else {
                                    statusMsg = "blocked: passwords, PINs, OTPs & cards are not allowed"
                                }
                            }
                        }
                        if (memories.isNotEmpty()) {
                            DashAction("clear all", palette.secondary) {
                                memoryStore.clear()
                                refreshAll()
                                statusMsg = "cleared all memories"
                            }
                        }
                    }
                }
                HairlineDivider()
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    if (memories.isEmpty()) {
                        item {
                            Text(
                                text = "no saved memories yet.",
                                style = VisionTypography.bodyLight,
                                color = palette.secondary,
                                modifier = Modifier.padding(vertical = 20.dp)
                            )
                        }
                    }
                    items(memories, key = { it.key }) { item ->
                        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
                            Text(
                                text = "${item.key} (used ${item.useCount}x)",
                                style = VisionTypography.statusMono,
                                color = palette.secondary
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = item.value,
                                style = VisionTypography.bodyLight,
                                color = palette.primary
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                                DashAction("edit", palette.primary) {
                                    memKeyDraft = item.key
                                    memValDraft = item.value
                                }
                                DashAction("delete", palette.secondary) {
                                    memoryStore.deleteMemory(item.key)
                                    refreshAll()
                                    statusMsg = "deleted ${item.key}"
                                }
                            }
                        }
                        HairlineDivider()
                    }
                }
            }

            1 -> {
                // Code / Web Projects list
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    if (projects.isEmpty()) {
                        item {
                            Text(
                                text = "no projects yet. ask vision to build a website or code project!",
                                style = VisionTypography.bodyLight,
                                color = palette.secondary,
                                modifier = Modifier.padding(vertical = 20.dp)
                            )
                        }
                    }
                    items(projects, key = { it.first }) { (projName, fileCount) ->
                        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
                            Text(
                                text = projName,
                                style = VisionTypography.bodyLight,
                                color = palette.primary
                            )
                            Text(
                                text = "$fileCount file(s)",
                                style = VisionTypography.statusMono,
                                color = palette.secondary
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                                DashAction("preview", palette.primary) {
                                    scope.launch {
                                        val res = withContext(Dispatchers.IO) {
                                            workspaceTools.previewWebProject(projName)
                                        }
                                        statusMsg = res.get("message")?.asString
                                            ?: res.get("hint")?.asString ?: "preview done"
                                    }
                                }
                                DashAction("zip & share", palette.primary) {
                                    scope.launch {
                                        val res = withContext(Dispatchers.IO) {
                                            workspaceTools.exportProjectZip(projName, share = true)
                                        }
                                        statusMsg = res.get("message")?.asString
                                            ?: res.get("hint")?.asString ?: "exported"
                                    }
                                }
                                DashAction("delete", palette.secondary) {
                                    workspaceTools.deleteProject(projName)
                                    refreshAll()
                                    statusMsg = "deleted $projName"
                                }
                            }
                        }
                        HairlineDivider()
                    }
                }
            }

            else -> {
                // Routines tab
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                    DashInputBox(
                        value = routineNameDraft,
                        placeholder = "routine name (e.g. gym mode)",
                        onValueChange = { routineNameDraft = it }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    DashInputBox(
                        value = routineDescDraft,
                        placeholder = "what should it do?",
                        onValueChange = { routineDescDraft = it }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    DashAction("add routine", palette.primary) {
                        if (routineNameDraft.isNotBlank() && routineDescDraft.isNotBlank()) {
                            val stepTask = com.google.gson.JsonObject().apply {
                                addProperty("tool", "deep_think_plan")
                                add("args", com.google.gson.JsonObject().apply {
                                    addProperty("task", routineDescDraft.trim())
                                })
                            }
                            val stepsJson = com.google.gson.JsonArray().apply { add(stepTask) }.toString()
                            val saveRes = routineStore.saveRoutineDetailed(routineNameDraft, routineDescDraft, stepsJson)
                            if (saveRes.ok) {
                                routineNameDraft = ""
                                routineDescDraft = ""
                                refreshAll()
                            }
                            statusMsg = saveRes.message
                        }
                    }
                }
                HairlineDivider()
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(routines, key = { it.name }) { r ->
                        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
                            Text(
                                text = r.name + if (r.builtIn) " (preset)" else " (custom)",
                                style = VisionTypography.statusMono,
                                color = palette.primary
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = r.description,
                                style = VisionTypography.bodyLight,
                                color = palette.secondary
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                                if (r.steps.isNotEmpty()) {
                                    DashAction("run now", palette.primary) {
                                        statusMsg = "running ${r.name}..."
                                        scope.launch {
                                            val out = withContext(Dispatchers.IO) {
                                                controller.runRoutineDirect(r.name)
                                            }
                                            val stepsRan = out.get("steps_executed")?.asInt ?: 0
                                            statusMsg = "ran ${r.name} ($stepsRan steps)"
                                        }
                                    }
                                }
                                if (!r.builtIn) {
                                    DashAction("delete", palette.secondary) {
                                        routineStore.deleteRoutine(r.name)
                                        refreshAll()
                                        statusMsg = "deleted ${r.name}"
                                    }
                                }
                            }
                        }
                        HairlineDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun DashInputBox(
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit
) {
    val palette = LocalVisionPalette.current
    val onePx = with(LocalDensity.current) { 1.toDp() }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .border(onePx, palette.divider)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        if (value.isEmpty()) {
            Text(text = placeholder, style = VisionTypography.statusMono, color = palette.secondary)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = VisionTypography.bodyLight.copy(color = palette.primary),
            cursorBrush = SolidColor(palette.primary),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun DashAction(
    label: String,
    color: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit
) {
    Text(
        text = label,
        style = VisionTypography.statusMono,
        color = color,
        modifier = Modifier
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(vertical = 4.dp)
    )
}

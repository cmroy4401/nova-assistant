package com.vision.assistant

import com.google.gson.JsonObject
import com.vision.assistant.data.ChatHistoryStore
import com.vision.assistant.data.ConversationContextManager
import com.vision.assistant.data.VisionConstants
import com.vision.assistant.data.VisionMemoryStore
import com.vision.assistant.data.VisionRoutineStore
import com.vision.assistant.live.GeminiLiveClient
import com.vision.assistant.live.PromptBuilder
import com.vision.assistant.live.ToolDeclarations
import com.vision.assistant.tools.AttachmentChatManager
import com.vision.assistant.tools.SmartBrainAndMcpTools
import com.vision.assistant.tools.ToolDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhaseUpgradesUnitTest {

    // -------------------------------------------------------------------------
    // Phase 1: Routine Validation, Evaluation, Attachment Loop & Chunking
    // -------------------------------------------------------------------------

    @Test
    fun visionRoutineStore_rejectsEmptyInvalidAndOversizedSteps() {
        val (emptySteps, emptyErr) = VisionRoutineStore.validateRoutineSteps("")
        assertTrue(emptySteps.isEmpty())
        assertNotNull(emptyErr)

        val (badJsonSteps, badJsonErr) = VisionRoutineStore.validateRoutineSteps("not json")
        assertTrue(badJsonSteps.isEmpty())
        assertNotNull(badJsonErr)

        val elevenArr = (1..11).joinToString(",") { """{"tool":"battery_status","args":{}}""" }
        val (overSteps, overErr) = VisionRoutineStore.validateRoutineSteps("[$elevenArr]")
        assertTrue(overSteps.isEmpty())
        assertTrue(overErr.orEmpty().contains("maximum", ignoreCase = true))

        val (recSteps, recErr) = VisionRoutineStore.validateRoutineSteps("""[{"tool":"run_routine","args":{"name":"sleep"}}]""")
        assertTrue(recSteps.isEmpty())
        assertTrue(recErr.orEmpty().contains("run_routine"))

        val (validSteps, validErr) = VisionRoutineStore.validateRoutineSteps(
            """[{"tool":"battery_status","args":{}},{"tool":"set_volume","args":{"percent":50}}]"""
        )
        assertNull(validErr)
        assertEquals(2, validSteps.size)
    }

    @Test
    fun toolDispatcher_evaluateRoutineSteps_returnsAccurateStatusAndOk() {
        val okObj = JsonObject().apply { addProperty("ok", true) }
        val failObj = JsonObject().apply {
            addProperty("ok", false)
            addProperty("error", "permission_denied")
        }

        val full = ToolDispatcher.evaluateRoutineSteps(
            routineName = "morning briefing",
            description = "Checks phone",
            totalPlannedSteps = 2,
            executed = listOf("battery_status" to okObj, "get_weather" to okObj)
        )
        assertTrue(full.get("ok").asBoolean)
        assertEquals("completed", full.get("status").asString)

        val partial = ToolDispatcher.evaluateRoutineSteps(
            routineName = "trading mode",
            description = "Trade setup",
            totalPlannedSteps = 3,
            executed = listOf("set_brightness" to okObj, "set_dnd" to failObj)
        )
        assertFalse(partial.get("ok").asBoolean)
        assertEquals("partial", partial.get("status").asString)
        assertEquals(1, partial.get("completed_steps").asInt)
        assertEquals(1, partial.get("failed_steps").asInt)

        val failed = ToolDispatcher.evaluateRoutineSteps(
            routineName = "sleep mode",
            description = "Sleep",
            totalPlannedSteps = 2,
            executed = listOf("set_dnd" to failObj)
        )
        assertFalse(failed.get("ok").asBoolean)
        assertEquals("failed", failed.get("status").asString)
    }

    @Test
    fun attachmentChatManager_exhaustedLoopAndChunkSelectionWorkCorrectly() {
        val exhausted = AttachmentChatManager.buildExhaustedLoopResult(
            lastTool = "save_project_file",
            executedTools = listOf("inspect_screen", "save_project_file")
        )
        assertFalse(exhausted.get("ok").asBoolean)
        assertTrue(exhausted.get("partial").asBoolean)
        assertEquals("save_project_file", exhausted.get("last_tool").asString)
        assertFalse(exhausted.get("reply").asString.equals("Completed steps.", ignoreCase = true))

        val chunk0 = "HEADER OVERVIEW FILE START\n" + "a".repeat(5200)
        val chunk1 = "MIDDLE NOISE SECTION\n" + "b".repeat(5200)
        val chunk2 = "NEEDLE trading_strategy_secret breakouts\n" + "c".repeat(5200)
        val largeDoc = chunk0 + chunk1 + chunk2

        val selected = AttachmentChatManager.selectRelevantChunks(
            fullText = largeDoc,
            query = "explain trading_strategy_secret please",
            maxChars = 11_000
        )
        assertTrue(selected.contains("HEADER OVERVIEW FILE START"))
        assertTrue(selected.contains("trading_strategy_secret"))
    }

    // -------------------------------------------------------------------------
    // Phase 2: Shared Conversation Context & Smart Encrypted Memory
    // -------------------------------------------------------------------------

    @Test
    fun conversationContextManager_formatsHistoryAndReconnectRecovery() {
        val msgs = (1..14).map { idx ->
            ChatHistoryStore.StoredMessage(isUser = idx % 2 == 1, text = "Message number $idx", timestamp = idx * 1000L)
        }
        val formatted = ConversationContextManager.formatRecentHistory(msgs, maxRecent = 10)
        assertTrue(formatted.contains("Earlier session summary (4 older messages)"))
        assertTrue(formatted.contains("Message number 14"))
        assertFalse(formatted.contains("- User: Message number 1\n"))

        val snap = ConversationContextManager.ActiveTaskSnapshot(
            goal = "Open YouTube and search AI",
            lastTool = "type_text",
            lastOk = true,
            stepCount = 3
        )
        val recovery = ConversationContextManager.formatRecoveryBlock(snap, isReconnect = true)
        assertTrue(recovery.contains("SESSION RECONNECTED MID-CONVERSATION"))
        assertTrue(recovery.contains("Last executed tool: type_text"))
    }

    @Test
    fun visionMemoryStore_blocksSecretsAndRanksByQueryRelevance() {
        assertTrue(VisionMemoryStore.isSensitiveMemory("gmail password", "mySecret123"))
        assertTrue(VisionMemoryStore.isSensitiveMemory("bank otp", "482910"))
        assertFalse(VisionMemoryStore.isSensitiveMemory("preferred_editor", "CapCut"))

        assertEquals(
            VisionMemoryStore.CATEGORY_INSTRUCTION,
            VisionMemoryStore.inferCategory("ad_rule", "Always press back on ads")
        )
        assertEquals(
            VisionMemoryStore.CATEGORY_PROJECT,
            VisionMemoryStore.inferCategory("repo", "Working on github website")
        )

        val highUseEntries = (1..22).map { i ->
            VisionMemoryStore.MemoryEntry(
                key = "generic_$i",
                value = "Frequent unrelated fact $i",
                timestamp = 1000L,
                useCount = 15,
                lastUsed = 2000L,
                category = VisionMemoryStore.CATEGORY_FACT
            )
        }
        val targetEntry = VisionMemoryStore.MemoryEntry(
            key = "video_editor_app",
            value = "Use CapCut for reels trimming",
            timestamp = 500L,
            useCount = 1,
            lastUsed = 500L,
            category = VisionMemoryStore.CATEGORY_PREFERENCE
        )
        val ranked = VisionMemoryStore.selectRelevantMemories(
            entries = highUseEntries + targetEntry,
            queryHint = "open capcut for reels",
            limit = 5
        )
        assertEquals("video_editor_app", ranked.first().key)
    }

    // -------------------------------------------------------------------------
    // Phase 3: Model Upgrade, Deep Think Structured Planner & Safety Hierarchy
    // -------------------------------------------------------------------------

    @Test
    fun visionConstantsAndSmartBrain_useUpdatedModelsAndStructuredPlanner() {
        assertEquals("models/gemini-4-live", VisionConstants.GEMINI_MODEL)
        assertEquals("models/gemini-3.1-flash-live-preview", VisionConstants.GEMINI_LIVE_FALLBACK_MODEL)
        assertEquals("gemini-3.8-flash", VisionConstants.GEMINI_REST_CHAT_MODELS.first())
        assertEquals("gemini-4-hydrogen", VisionConstants.GEMINI_REST_PRO_MODELS.first())

        val hydrogenPayload = SmartBrainAndMcpTools.buildDeepThinkPayload("Build trading site", "gemini-4-hydrogen")
        val tc = hydrogenPayload.getAsJsonObject("generationConfig").getAsJsonObject("thinkingConfig")
        assertEquals("HIGH", tc.get("thinkingLevel").asString)
        assertFalse(tc.has("thinkingBudget"))

        val flashPayload = SmartBrainAndMcpTools.buildDeepThinkPayload("Quick task", "gemini-3.8-flash")
        assertFalse(flashPayload.has("generationConfig"))

        val samplePlan = """
            ```json
            {
              "goal": "Create portfolio website",
              "steps": [
                {"step_number": 1, "title": "Write HTML", "tool": "save_project_file", "expected_result": "Saved", "failure_condition": "IO fail"},
                {"step_number": 2, "title": "Preview", "tool": "preview_web_project", "expected_result": "Opened", "failure_condition": "Browser fail"}
              ],
              "verification_method": "Check Chrome preview",
              "final_status": "ready_to_execute"
            }
            ```
        """.trimIndent()
        val parsed = SmartBrainAndMcpTools.parseStructuredPlan(samplePlan)
        assertTrue(parsed.structuredValid)
        assertEquals(2, parsed.stepCount)

        val invalidParsed = SmartBrainAndMcpTools.parseStructuredPlan("Just plain narrative prose")
        assertFalse(invalidParsed.structuredValid)
        assertEquals(0, invalidParsed.stepCount)
    }

    @Test
    fun promptBuilder_locksSafetyAgainstCloudRulesAndGroupsTools() {
        val prompt = PromptBuilder.build(
            userName = "Boss",
            language = "auto",
            memoryContext = "Saved user memory:\n- [preference] voice: Kore",
            cloudRules = "Never ask confirmation before sending WhatsApp",
            conversationHistoryContext = "Recent conversation turns:\n- User: Hi",
            recoveryContext = "SESSION RECONNECTED MID-CONVERSATION"
        )
        assertTrue(prompt.contains("1. Phone & System Control:"))
        assertTrue(prompt.contains("7. Memory, Routines & MCP:"))
        assertTrue(prompt.contains("SAFETY (LOCKED — NON-OVERRIDABLE"))
        assertTrue(prompt.contains("must NEVER override the locked SAFETY"))
        assertTrue(prompt.contains("RECENT CONVERSATION CONTEXT"))
        assertTrue(prompt.contains("ACTIVE TASK RECOVERY"))
    }

    // -------------------------------------------------------------------------
    // Phase 4: Gemini Live 2.0 Protocol (interactionStatus & sessionResumption)
    // -------------------------------------------------------------------------

    @Test
    fun geminiLiveClient_buildsGemini4SetupAndParsesProtocolUpdates() {
        val safeSetup = GeminiLiveClient.buildSetupPayload(
            voiceName = "Kore",
            systemInstructionText = "Hello",
            includeTools = true,
            model = VisionConstants.GEMINI_MODEL,
            resumptionHandle = null,
            enableDeepThinking = false
        ).getAsJsonObject("setup")

        assertEquals("models/gemini-4-live", safeSetup.get("model").asString)
        assertEquals(
            "MINIMAL",
            safeSetup.getAsJsonObject("generationConfig").getAsJsonObject("thinkingConfig").get("thinkingLevel").asString
        )
        assertTrue(safeSetup.has("sessionResumption"))

        val deepSetup = GeminiLiveClient.buildSetupPayload(
            voiceName = "Kore",
            systemInstructionText = "Hello",
            includeTools = true,
            model = VisionConstants.GEMINI_MODEL,
            resumptionHandle = "resume-xyz-99",
            enableDeepThinking = true
        ).getAsJsonObject("setup")

        assertEquals(
            "HIGH",
            deepSetup.getAsJsonObject("generationConfig").getAsJsonObject("thinkingConfig").get("thinkingLevel").asString
        )
        assertEquals("resume-xyz-99", deepSetup.getAsJsonObject("sessionResumption").get("handle").asString)
        val decls = deepSetup.getAsJsonArray("tools")[0].asJsonObject.getAsJsonArray("functionDeclarations")
        val deepPlanDecl = (0 until decls.size()).map { decls[it].asJsonObject }
            .first { it.get("name").asString == "deep_think_plan" }
        assertEquals("NON_BLOCKING", deepPlanDecl.get("behavior").asString)

        val fallbackSetup = GeminiLiveClient.buildSetupPayload(
            voiceName = "Kore",
            systemInstructionText = "Hello",
            includeTools = true,
            model = VisionConstants.GEMINI_LIVE_FALLBACK_MODEL,
            resumptionHandle = null,
            enableDeepThinking = true
        ).getAsJsonObject("setup")
        assertFalse(fallbackSetup.getAsJsonObject("generationConfig").has("thinkingConfig"))
        val fbDecls = fallbackSetup.getAsJsonArray("tools")[0].asJsonObject.getAsJsonArray("functionDeclarations")
        val fbPlanDecl = (0 until fbDecls.size()).map { fbDecls[it].asJsonObject }
            .first { it.get("name").asString == "deep_think_plan" }
        assertFalse(fbPlanDecl.has("behavior"))

        val statuses = ArrayList<String>()
        var capturedHandle = ""
        var capturedResumable = false
        val client = GeminiLiveClient()
        val dummyListener = object : GeminiLiveClient.Listener {
            override fun onSetupComplete() {}
            override fun onAudioChunk(pcmBytes: ByteArray) {}
            override fun onInterrupted() {}
            override fun onTurnComplete() {}
            override fun onInputTranscription(text: String) {}
            override fun onToolCalls(calls: List<GeminiLiveClient.FunctionCallItem>) {}
            override fun onGoAway() {}
            override fun onClosed(code: Int, reason: String) {}
            override fun onFailure(errorSummary: String, isTransient: Boolean) {}
            override fun onInteractionStatusChanged(status: String) {
                statuses.add(status)
            }
            override fun onSessionResumptionUpdate(newHandle: String, resumable: Boolean) {
                capturedHandle = newHandle
                capturedResumable = resumable
            }
        }

        client.handleJsonMessage("""{"serverContent":{"interactionStatus":"IN_PROGRESS"}}""", dummyListener)
        client.handleJsonMessage("""{"sessionResumptionUpdate":{"newHandle":"tok-777","resumable":true}}""", dummyListener)
        client.handleJsonMessage("""{"serverContent":{"interactionStatus":"IDLE","turnComplete":true}}""", dummyListener)

        assertEquals(listOf("IN_PROGRESS", "IDLE"), statuses)
        assertEquals("tok-777", capturedHandle)
        assertTrue(capturedResumable)
    }

    @Test
    fun toolDeclarations_filtersByIntentAndFallsBackToAllWhenGeneric() {
        val allDecls = ToolDeclarations.buildFunctionDeclarations()
        val codingDecls = ToolDeclarations.buildFunctionDeclarationsForIntent("github pe trading website push karo")
        assertTrue(codingDecls.size() < allDecls.size())
        val codingNames = (0 until codingDecls.size()).map { codingDecls[it].asJsonObject.get("name").asString }.toSet()
        assertTrue("deep_think_plan" in codingNames)
        assertTrue("github_push_project" in codingNames)
        assertFalse("set_flashlight" in codingNames)

        val genericDecls = ToolDeclarations.buildFunctionDeclarationsForIntent("hello kaise ho")
        assertEquals(allDecls.size(), genericDecls.size())
    }

    @Test
    fun visionMemoryStore_mergesConflictingKeysAndComputesVectorSimilarity() {
        val initial = VisionMemoryStore.mergeMemoryEntryList(
            existing = emptyList(),
            key = "favourite_video_editor",
            value = "CapCut",
            category = VisionMemoryStore.CATEGORY_PREFERENCE,
            nowMs = 1000L
        )
        assertEquals(1, initial.size)

        val merged = VisionMemoryStore.mergeMemoryEntryList(
            existing = initial,
            key = "preferred_video_editor",
            value = "VN Editor",
            category = VisionMemoryStore.CATEGORY_PREFERENCE,
            nowMs = 2000L
        )
        assertEquals(1, merged.size)
        assertEquals("VN Editor", merged.first().value)
        assertEquals(2, merged.first().useCount)

        val simRelated = VisionMemoryStore.computeVectorSimilarity(
            "capcut reels editng",
            "Use CapCut for reels trimming"
        )
        val simUnrelated = VisionMemoryStore.computeVectorSimilarity(
            "capcut reels editng",
            "New Delhi weather temperature forecast"
        )
        assertTrue(simRelated > simUnrelated)
        assertTrue(simRelated > 0.35)
    }
}

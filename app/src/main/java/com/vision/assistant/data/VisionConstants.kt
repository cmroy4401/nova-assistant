package com.vision.assistant.data

/**
 * Core app-wide constants for wake phrases, Gemini Live model/endpoint, and voices.
 */
object VisionConstants {
    val WAKE_PHRASES: List<String> = listOf("hey vision", "ok vision", "vision")

    const val GEMINI_MODEL = "models/gemini-4-live"
    const val GEMINI_LIVE_FALLBACK_MODEL = "models/gemini-3.1-flash-live-preview"
    const val GEMINI_WS_ENDPOINT =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

    val GEMINI_REST_CHAT_MODELS: List<String> = listOf(
        "gemini-3.8-flash",
        "gemini-3.5-flash-lite",
        "gemini-4-hydrogen"
    )
    val GEMINI_REST_PRO_MODELS: List<String> = listOf(
        "gemini-4-hydrogen",
        "gemini-3.8-flash"
    )

    const val DEFAULT_VOICE = "Kore"
    val FEMALE_VOICES: Set<String> = setOf("Kore", "Aoede", "Leda", "Zephyr")
    val ALL_VOICES: List<String> = listOf(
        "Aoede",
        "Charon",
        "Kore",
        "Fenrir",
        "Puck",
        "Leda",
        "Orus",
        "Zephyr"
    )
}

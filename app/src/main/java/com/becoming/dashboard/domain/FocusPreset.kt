package com.becoming.dashboard.domain

data class FocusPreset(
    val presetId: String,
    val name: String,
    val defaultDurationMinutes: Int,
    val feedRemindersEnabled: Boolean,
    val isWindDown: Boolean = false,
    val isBuiltIn: Boolean = true,
    val allowedAppsPackages: Set<String> = DEFAULT_ALLOWED_PACKAGES,
    val sortOrder: Int = 0
) {
    companion object {
        const val ID_STUDY = "preset-study"
        const val ID_WORK = "preset-work"
        const val ID_FITNESS = "preset-fitness"
        const val ID_PERSONAL = "preset-personal"
        const val ID_WIND_DOWN = "preset-wind-down"

        val DEFAULT_ALLOWED_PACKAGES: Set<String> = setOf(
            "com.android.dialer",
            "com.google.android.dialer",
            "com.whatsapp",
            "com.google.android.calculator",
            "com.android.calculator2",
            "com.openai.chatgpt",
            "com.anthropic.claude"
        )

        fun builtInDefaults(): List<FocusPreset> = listOf(
            FocusPreset(
                presetId = ID_STUDY,
                name = "Study",
                defaultDurationMinutes = 25,
                feedRemindersEnabled = true,
                isWindDown = false,
                isBuiltIn = true,
                sortOrder = 0
            ),
            FocusPreset(
                presetId = ID_WORK,
                name = "Work",
                defaultDurationMinutes = 45,
                feedRemindersEnabled = true,
                isWindDown = false,
                isBuiltIn = true,
                sortOrder = 1
            ),
            FocusPreset(
                presetId = ID_FITNESS,
                name = "Fitness",
                defaultDurationMinutes = 30,
                feedRemindersEnabled = false,
                isWindDown = false,
                isBuiltIn = true,
                sortOrder = 2
            ),
            FocusPreset(
                presetId = ID_PERSONAL,
                name = "Personal",
                defaultDurationMinutes = 20,
                feedRemindersEnabled = true,
                isWindDown = false,
                isBuiltIn = true,
                sortOrder = 3
            ),
            FocusPreset(
                presetId = ID_WIND_DOWN,
                name = "Wind-down",
                defaultDurationMinutes = 45,
                feedRemindersEnabled = true,
                isWindDown = true,
                isBuiltIn = true,
                sortOrder = 4
            )
        )

        /**
         * Maps legacy mode strings ("STUDY", "BEDTIME") cleanly so old Study/Bedtime records
         * always stay visible in History alongside Work, Fitness, Personal, and custom presets.
         */
        fun resolveDisplayLabel(presetNameSnapshot: String?, legacyMode: String?): String {
            if (!presetNameSnapshot.isNullOrBlank()) return presetNameSnapshot
            return when (legacyMode?.uppercase()) {
                "STUDY" -> "Study"
                "BEDTIME", "WIND_DOWN" -> "Wind-down"
                else -> "Focus"
            }
        }
    }
}

package com.hyouka.quasarplayer.ui.settings

enum class AppTheme {
    SYSTEM, LIGHT, DARK
}

enum class AudioBalancingMode(val displayName: String, val gainMb: Int) {
    GENTLE("Gentle", 200),
    BALANCED("Balanced", 350),
    STRONG("Strong", 500);

    companion object {
        fun fromString(value: String?): AudioBalancingMode {
            return try {
                if (value != null) valueOf(value) else BALANCED
            } catch (_: Exception) {
                BALANCED
            }
        }
    }
}

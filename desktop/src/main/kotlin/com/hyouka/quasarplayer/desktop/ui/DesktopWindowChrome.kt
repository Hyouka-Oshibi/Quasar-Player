package com.hyouka.quasarplayer.desktop.ui

import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference

private interface DwmApi : Library {
    fun DwmSetWindowAttribute(
        hwnd: Pointer,
        dwAttribute: Int,
        pvAttribute: IntByReference,
        cbAttribute: Int
    ): Int
}

/**
 * Syncs the native OS window title bar (Windows 10/11 DWM & macOS NSAppearance)
 * with Quasar's active Light / Dark / System theme in real time.
 */
object DesktopWindowChrome {
    private const val DWMWA_USE_IMMERSIVE_DARK_MODE = 20
    private const val DWMWA_USE_IMMERSIVE_DARK_MODE_PRE_20H1 = 19
    private const val DWMWA_CAPTION_COLOR = 35
    private const val DWMWA_TEXT_COLOR = 36

    private val dwm: DwmApi? by lazy {
        try {
            Native.load("dwmapi", DwmApi::class.java)
        } catch (_: Throwable) {
            null
        }
    }

    fun applyTitleBarTheme(
        window: ComposeWindow,
        darkTheme: Boolean,
        captionColor: Color,
        textColor: Color
    ) {
        val osName = System.getProperty("os.name").orEmpty().lowercase()
        when {
            osName.contains("win") -> applyWindowsTitleBar(window, darkTheme, captionColor, textColor)
            osName.contains("mac") || osName.contains("darwin") -> applyMacTitleBar(window, darkTheme)
        }
    }

    private fun applyWindowsTitleBar(
        window: ComposeWindow,
        darkTheme: Boolean,
        captionColor: Color,
        textColor: Color
    ) {
        val api = dwm ?: return
        try {
            val hwnd = Native.getWindowPointer(window) ?: return
            val darkFlag = IntByReference(if (darkTheme) 1 else 0)
            val hr = api.DwmSetWindowAttribute(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE, darkFlag, 4)
            if (hr != 0) {
                api.DwmSetWindowAttribute(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE_PRE_20H1, darkFlag, 4)
            }

            // Windows 11 DWM COLORREF uses 0x00BBGGRR byte order
            val captionRef = IntByReference(toColorRef(captionColor))
            api.DwmSetWindowAttribute(hwnd, DWMWA_CAPTION_COLOR, captionRef, 4)

            val textRef = IntByReference(toColorRef(textColor))
            api.DwmSetWindowAttribute(hwnd, DWMWA_TEXT_COLOR, textRef, 4)
        } catch (_: Throwable) {
            // Safely ignore on older Windows builds that don't expose DWMWA_CAPTION_COLOR
        }
    }

    private fun applyMacTitleBar(window: ComposeWindow, darkTheme: Boolean) {
        try {
            window.rootPane?.putClientProperty(
                "apple.awt.windowAppearance",
                if (darkTheme) "NSAppearanceNameDarkAqua" else "NSAppearanceNameAqua"
            )
        } catch (_: Throwable) {}
    }

    private fun toColorRef(color: Color): Int {
        val argb = color.toArgb()
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return (b shl 16) or (g shl 8) or r
    }
}

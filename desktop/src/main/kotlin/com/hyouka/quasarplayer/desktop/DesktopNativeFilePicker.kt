package com.hyouka.quasarplayer.desktop

import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.io.FilenameFilter
import java.util.concurrent.TimeUnit
import javax.swing.JFileChooser
import javax.swing.UIManager
import javax.swing.filechooser.FileNameExtensionFilter

/**
 * Cross-platform native file and folder chooser:
 * - Windows: native Windows Explorer (FileDialog for multi-file selection, WinForms Explorer dialog for folders)
 * - macOS: native Finder (FileDialog + apple.awt.fileDialogForDirectories)
 * - Linux: native desktop picker via zenity or kdialog, falling back to system-L&F JFileChooser
 */
object DesktopNativeFilePicker {

    fun resolveStartDirectory(vararg candidates: String?): File {
        for (raw in candidates) {
            val cleaned = raw?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val f = File(cleaned)
            if (f.isDirectory) return f
            val parent = f.parentFile
            if (parent != null && parent.isDirectory) return parent
        }
        val home = File(System.getProperty("user.home") ?: ".")
        val downloads = File(home, "Downloads")
        return if (downloads.isDirectory) downloads else home
    }

    fun pickFiles(
        parent: Frame? = null,
        title: String,
        initialDirectory: File? = null,
        extensions: List<String> = emptyList(),
        filterDescription: String = "Files",
        allowMultiple: Boolean = false
    ): List<File> {
        val startDir = resolveStartDirectory(initialDirectory?.absolutePath)
        val os = System.getProperty("os.name").orEmpty().lowercase()

        return when {
            os.contains("win") -> pickFilesAwtNative(parent, title, startDir, extensions, allowMultiple, isWindows = true)
            os.contains("mac") || os.contains("darwin") -> pickFilesAwtNative(parent, title, startDir, extensions, allowMultiple, isWindows = false)
            else -> pickFilesLinuxNative(title, startDir, extensions, filterDescription, allowMultiple)
                ?: pickFilesSwingFallback(title, startDir, extensions, filterDescription, allowMultiple)
        }
    }

    private data class NativeDirOutcome(val dir: File?)

    fun pickDirectory(
        parent: Frame? = null,
        title: String,
        initialDirectory: File? = null
    ): File? {
        val startDir = resolveStartDirectory(initialDirectory?.absolutePath)
        val os = System.getProperty("os.name").orEmpty().lowercase()

        return when {
            os.contains("win") -> {
                val native = pickDirectoryWindowsExplorer(title, startDir)
                if (native != null) native.dir else pickDirectorySwingFallback(title, startDir)
            }
            os.contains("mac") || os.contains("darwin") -> pickDirectoryMacNative(parent, title, startDir)
            else -> {
                val native = pickDirectoryLinuxNative(title, startDir)
                if (native != null) native.dir else pickDirectorySwingFallback(title, startDir)
            }
        }
    }

    private fun pickFilesAwtNative(
        parent: Frame?,
        title: String,
        startDir: File,
        extensions: List<String>,
        allowMultiple: Boolean,
        isWindows: Boolean
    ): List<File> {
        val normalizedExts = extensions.map { it.trim().removePrefix(".").lowercase() }.filter { it.isNotEmpty() }
        val dialog = FileDialog(parent, title, FileDialog.LOAD)
        try {
            dialog.isMultipleMode = allowMultiple
            if (startDir.isDirectory) {
                dialog.directory = startDir.absolutePath
            }
            if (normalizedExts.isNotEmpty()) {
                if (isWindows) {
                    dialog.file = normalizedExts.joinToString(";") { "*.$it" }
                } else {
                    dialog.filenameFilter = FilenameFilter { _, name ->
                        val ext = name.substringAfterLast('.', "").lowercase()
                        ext in normalizedExts
                    }
                }
            }
            dialog.isVisible = true
            val selected = dialog.files?.toList().orEmpty()
            return if (normalizedExts.isEmpty()) {
                selected.filter { it.isFile }
            } else {
                selected.filter { it.isFile && it.extension.lowercase() in normalizedExts }
            }
        } finally {
            dialog.dispose()
        }
    }

    private fun pickDirectoryMacNative(parent: Frame?, title: String, startDir: File): File? {
        val prev = System.getProperty("apple.awt.fileDialogForDirectories")
        System.setProperty("apple.awt.fileDialogForDirectories", "true")
        val dialog = FileDialog(parent, title, FileDialog.LOAD)
        return try {
            if (startDir.isDirectory) {
                dialog.directory = startDir.absolutePath
            }
            dialog.isVisible = true
            val dir = dialog.directory
            val file = dialog.file
            if (dir != null && file != null) File(dir, file).takeIf { it.isDirectory } else null
        } finally {
            dialog.dispose()
            if (prev == null) System.clearProperty("apple.awt.fileDialogForDirectories")
            else System.setProperty("apple.awt.fileDialogForDirectories", prev)
        }
    }

    /**
     * Opens the native Windows Explorer folder picker using PowerShell + WinForms OpenFileDialog
     * configured for folder selection (supports Quick Access, address bar, and initial directory).
     */
    private fun pickDirectoryWindowsExplorer(title: String, startDir: File): NativeDirOutcome? {
        val safeTitle = title.replace("'", "''")
        val safeInit = startDir.absolutePath.replace("'", "''")
        val script = """
            ${'$'}ProgressPreference = 'SilentlyContinue'
            [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
            Add-Type -AssemblyName System.Windows.Forms
            [System.Windows.Forms.Application]::EnableVisualStyles()
            ${'$'}dlg = New-Object System.Windows.Forms.OpenFileDialog
            ${'$'}dlg.Title = '$safeTitle'
            ${'$'}dlg.InitialDirectory = '$safeInit'
            ${'$'}dlg.ValidateNames = ${'$'}false
            ${'$'}dlg.CheckFileExists = ${'$'}false
            ${'$'}dlg.CheckPathExists = ${'$'}true
            ${'$'}dlg.FileName = 'Select Folder'
            if (${'$'}dlg.ShowDialog() -eq [System.Windows.Forms.DialogResult]::OK) {
                [Console]::Out.WriteLine([System.IO.Path]::GetDirectoryName(${'$'}dlg.FileName))
            }
        """.trimIndent()

        val encoded = java.util.Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))
        return try {
            val proc = ProcessBuilder(
                "powershell.exe",
                "-NoProfile",
                "-STA",
                "-WindowStyle", "Hidden",
                "-EncodedCommand", encoded
            ).redirectErrorStream(false).start()
            val out = proc.inputStream.bufferedReader(Charsets.UTF_8).readText().trim()
            if (proc.waitFor(5, TimeUnit.MINUTES) && proc.exitValue() == 0) {
                NativeDirOutcome(out.takeIf { it.isNotEmpty() }?.let { File(it) }?.takeIf { it.isDirectory })
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun pickFilesLinuxNative(
        title: String,
        startDir: File,
        extensions: List<String>,
        filterDescription: String,
        allowMultiple: Boolean
    ): List<File>? {
        val normalizedExts = extensions.map { it.trim().removePrefix(".").lowercase() }.filter { it.isNotEmpty() }
        val startPath = startDir.absolutePath.trimEnd('/') + "/"

        if (commandExists("zenity")) {
            val args = mutableListOf(
                "zenity", "--file-selection",
                "--title=$title",
                "--filename=$startPath",
                "--separator=\n"
            )
            if (allowMultiple) args.add("--multiple")
            if (normalizedExts.isNotEmpty()) {
                val patterns = normalizedExts.flatMap { listOf("*.$it", "*.${it.uppercase()}") }.joinToString(" ")
                args.add("--file-filter=$filterDescription | $patterns")
            }
            val lines = runNativePickerCommand(args) ?: return emptyList()
            return lines.map { File(it) }.filter { it.isFile }
        }

        if (commandExists("kdialog")) {
            val args = mutableListOf("kdialog", "--getopenfilename", startPath)
            if (normalizedExts.isNotEmpty()) {
                val patterns = normalizedExts.joinToString(" ") { "*.$it" }
                args.add("$patterns|$filterDescription")
            }
            if (allowMultiple) {
                args.add("--multiple")
                args.add("--separate-output")
            }
            args.add("--title")
            args.add(title)
            val lines = runNativePickerCommand(args) ?: return emptyList()
            return lines.map { File(it) }.filter { it.isFile }
        }

        return null
    }

    private fun pickDirectoryLinuxNative(title: String, startDir: File): NativeDirOutcome? {
        val startPath = startDir.absolutePath.trimEnd('/') + "/"
        if (commandExists("zenity")) {
            val lines = runNativePickerCommand(
                listOf("zenity", "--file-selection", "--directory", "--title=$title", "--filename=$startPath")
            )
            return NativeDirOutcome(lines?.firstOrNull()?.let { File(it) }?.takeIf { it.isDirectory })
        }
        if (commandExists("kdialog")) {
            val lines = runNativePickerCommand(
                listOf("kdialog", "--getexistingdirectory", startPath, "--title", title)
            )
            return NativeDirOutcome(lines?.firstOrNull()?.let { File(it) }?.takeIf { it.isDirectory })
        }
        return null
    }

    private fun commandExists(command: String): Boolean {
        return try {
            val proc = ProcessBuilder("which", command).redirectErrorStream(true).start()
            proc.waitFor(2, TimeUnit.SECONDS) && proc.exitValue() == 0
        } catch (_: Exception) {
            false
        }
    }

    private fun runNativePickerCommand(args: List<String>): List<String>? {
        return try {
            val proc = ProcessBuilder(args).redirectErrorStream(false).start()
            val out = proc.inputStream.bufferedReader(Charsets.UTF_8).readText()
            if (proc.waitFor(5, TimeUnit.MINUTES) && proc.exitValue() == 0) {
                out.lines().map { it.trim() }.filter { it.isNotEmpty() }
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun ensureSystemLookAndFeel() {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName())
        } catch (_: Exception) {
        }
    }

    private fun pickFilesSwingFallback(
        title: String,
        startDir: File,
        extensions: List<String>,
        filterDescription: String,
        allowMultiple: Boolean
    ): List<File> {
        ensureSystemLookAndFeel()
        val chooser = JFileChooser(startDir).apply {
            dialogTitle = title
            isMultiSelectionEnabled = allowMultiple
            val normalized = extensions.map { it.trim().removePrefix(".") }.filter { it.isNotEmpty() }
            if (normalized.isNotEmpty()) {
                fileFilter = FileNameExtensionFilter(filterDescription, *normalized.toTypedArray())
            }
        }
        if (chooser.showOpenDialog(null) != JFileChooser.APPROVE_OPTION) return emptyList()
        return if (allowMultiple) {
            chooser.selectedFiles?.toList().orEmpty().filter { it.isFile }
        } else {
            listOfNotNull(chooser.selectedFile).filter { it.isFile }
        }
    }

    private fun pickDirectorySwingFallback(title: String, startDir: File): File? {
        ensureSystemLookAndFeel()
        val chooser = JFileChooser(startDir).apply {
            fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
            dialogTitle = title
        }
        return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
            chooser.selectedFile?.takeIf { it.isDirectory }
        } else {
            null
        }
    }
}

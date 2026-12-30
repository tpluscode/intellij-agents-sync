package com.github.tpluscode.agentssync.editor

import com.github.tpluscode.agentssync.service.AgentFileManager
import com.github.tpluscode.agentssync.service.AgentSyncSettingsService
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileDocumentManagerListener
import com.intellij.openapi.vfs.VirtualFile
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * Listens to document save events in IntelliJ editor tabs to synchronize changes
 * back into the AgentSyncSettingsService and cloud Settings Sync.
 */
class AgentFileDocumentListener : FileDocumentManagerListener {

    override fun beforeDocumentSaving(document: Document) {
        val fileDocumentManager = FileDocumentManager.getInstance()
        val virtualFile: VirtualFile = fileDocumentManager.getFile(document) ?: return
        val localTargetFile = AgentFileManager.getInstance().getLocalFile()

        if (virtualFile.isInLocalFileSystem && isGlobalFile(virtualFile.path, localTargetFile)) {
            val updatedText = document.text
            val settings = AgentSyncSettingsService.getInstance()
            if (settings.getContent() != updatedText) {
                settings.updateContent(updatedText, "Editor Tab", "Edited via IntelliJ Markdown Editor")
            }
        }
    }

    internal fun isGlobalFile(filePath: String, localTargetFile: File): Boolean {
        val documentPath = try {
            Path.of(filePath).toAbsolutePath().normalize()
        } catch (_: InvalidPathException) {
            return false
        } catch (_: SecurityException) {
            return false
        }
        val targetPath = try {
            localTargetFile.toPath().toAbsolutePath().normalize()
        } catch (_: InvalidPathException) {
            return false
        } catch (_: SecurityException) {
            return false
        }

        if (documentPath == targetPath) return true

        return try {
            Files.isSameFile(documentPath, targetPath)
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}

package com.github.tpluscode.agentssync.editor

import com.github.tpluscode.agentssync.service.AgentFileManager
import com.intellij.openapi.fileEditor.impl.NonProjectFileWritingAccessExtension
import com.intellij.openapi.vfs.VirtualFile
import java.io.File

class GlobalAgentFileWritingAccessExtension : NonProjectFileWritingAccessExtension {

    override fun isWritable(file: VirtualFile): Boolean {
        if (!file.isInLocalFileSystem) return false
        return isWritable(file.path, true, AgentFileManager.getInstance().getLocalFile())
    }

    internal fun isWritable(filePath: String, isInLocalFileSystem: Boolean, localTargetFile: File): Boolean {
        return isInLocalFileSystem && AgentFileDocumentListener().isGlobalFile(filePath, localTargetFile)
    }
}
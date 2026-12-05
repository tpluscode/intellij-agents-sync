package com.github.tpluscode.agentssync.service

import com.github.tpluscode.agentssync.model.AgentHistorySnapshot
import com.github.tpluscode.agentssync.model.AgentSymlinkConfig
import com.github.tpluscode.agentssync.model.AgentSyncState
import com.intellij.diff.DiffManager
import com.intellij.diff.DiffRequestFactory
import com.intellij.diff.merge.MergeResult
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Service responsible for bidirectional disk synchronization of the AGENTS.md file
 * and maintaining symlinks for all supported AI agents in their default locations.
 */
@Service(Service.Level.APP)
class AgentFileManager {

    private val LOG = Logger.getInstance(AgentFileManager::class.java)
    private val isWriting = AtomicBoolean(false)
    private val isMergeInProgress = AtomicBoolean(false)
    @Volatile
    private var lastMirroredContent: String? = null
    @Volatile
    private var designatedFilePath: Path? = null
    @Volatile
    private var project: Project? = null

    companion object {
        fun getInstance(): AgentFileManager {
            return ApplicationManager.getApplication().getService(AgentFileManager::class.java)
        }

        internal fun hasContentConflict(baseContent: String?, localContent: String, incomingContent: String): Boolean =
            baseContent != null && localContent != baseContent && incomingContent != baseContent && localContent != incomingContent

        internal fun findStartupMergeBase(state: AgentSyncState): String? {
            val currentHash = AgentHistorySnapshot.computeHash(state.content)
            val currentSnapshotIndex = state.history.indexOfFirst { it.contentHash == currentHash }

            return when {
                currentSnapshotIndex >= 0 -> state.history.drop(currentSnapshotIndex + 1).firstOrNull()?.content
                state.history.isNotEmpty() -> state.history.first().content
                state.content != AgentSyncState.DEFAULT_CONTENT -> AgentSyncState.DEFAULT_CONTENT
                else -> null
            }
        }

        internal fun shouldMergeStartupContent(state: AgentSyncState, localContent: String, localFileModifiedAt: Long): Boolean {
            val currentHash = AgentHistorySnapshot.computeHash(state.content)
            val currentSnapshot = state.history.firstOrNull { it.contentHash == currentHash }
            val localWasModifiedAfterSyncedContent = currentSnapshot?.let { localFileModifiedAt > it.timestamp } ?: false

            return !localWasModifiedAfterSyncedContent &&
                hasContentConflict(findStartupMergeBase(state), localContent, state.content)
        }

        fun resolvePath(rawPath: String): Path {
            val userHome = System.getProperty("user.home") ?: ""
            val resolved = if (rawPath.startsWith("~")) {
                rawPath.replaceFirst("~", userHome)
            } else {
                rawPath
            }
            return Paths.get(resolved).toAbsolutePath().normalize()
        }
    }

    /**
     * Initializes file mirroring and symlinks on startup.
     */
    fun initialize(project: Project? = null) {
        this.project = project
        val settings = AgentSyncSettingsService.getInstance()
        val state = settings.state
        val filePath = resolvePath(state.customFilePath)
        designatedFilePath = filePath

        try {
            if (Files.exists(filePath)) {
                // If local file exists, check if we should pull from it or push to it
                val localContent = Files.readString(filePath, Charsets.UTF_8)
                val localHash = AgentHistorySnapshot.computeHash(localContent)
                val stateHash = AgentHistorySnapshot.computeHash(settings.getContent())

                if (localHash != stateHash) {
                    val localFileModifiedAt = Files.getLastModifiedTime(filePath).toMillis()
                    val startupMergeBase = findStartupMergeBase(state)
                    if (startupMergeBase != null && shouldMergeStartupContent(state, localContent, localFileModifiedAt)) {
                        LOG.info("Local and synchronized AGENTS.md changes conflict; opening merge window")
                        lastMirroredContent = startupMergeBase
                        showMergeWindow(startupMergeBase, localContent, settings.getContent())
                    } else if (shouldImportLocalContent(state, localContent, localFileModifiedAt)) {
                        LOG.info("Syncing local AGENTS.md from $filePath into Settings Sync")
                        settings.updateContent(localContent, "Local File", "Loaded from local file on startup")
                    } else if (state.autoSyncToFile) {
                        writeFile(filePath, settings.getContent())
                    }
                }
            } else {
                // File doesn't exist yet, create parent dirs and write current content
                if (state.autoSyncToFile) {
                    writeFile(filePath, settings.getContent())
                }
            }

            if (state.symlinksEnabled) {
                updateSymlinks()
            }
        } catch (e: Exception) {
            LOG.warn("Error initializing AGENTS.md at $filePath", e)
        }

        if (lastMirroredContent == null) {
            lastMirroredContent = settings.getContent()
        }

        // Subscribe to state change events to mirror writes
        val busConnection = ApplicationManager.getApplication().messageBus.connect()
        busConnection.subscribe(AgentSyncListener.TOPIC, object : AgentSyncListener {
            override fun onContentUpdated(newContent: String, author: String, message: String) {
                if (isWriting.get()) return
                val currentSettings = AgentSyncSettingsService.getInstance().state
                if (currentSettings.autoSyncToFile) {
                    val targetPath = resolvePath(currentSettings.customFilePath)
                    designatedFilePath = targetPath
                    if (author == "Settings Sync") {
                        if (isMergeInProgress.get()) return
                        val localContent = if (Files.exists(targetPath)) {
                            runCatching { Files.readString(targetPath, Charsets.UTF_8) }.getOrNull()
                        } else {
                            null
                        }
                        val baseContent = lastMirroredContent

                        if (localContent != null && hasContentConflict(baseContent, localContent, newContent)) {
                            showMergeWindow(baseContent!!, localContent, newContent)
                            return
                        }

                        if (localContent != null && baseContent != null && localContent != baseContent && newContent == baseContent) {
                            AgentSyncSettingsService.getInstance().updateContent(
                                localContent,
                                "Local File",
                                "Preserved local AGENTS.md changes during Settings Sync"
                            )
                            return
                        }
                    }
                    writeFile(targetPath, newContent)
                    lastMirroredContent = newContent
                }
                if (currentSettings.symlinksEnabled) {
                    updateSymlinks()
                }
            }

            override fun onSettingsUpdated() {
                val currentSettings = AgentSyncSettingsService.getInstance().state
                if (currentSettings.autoSyncToFile) {
                    val targetPath = resolvePath(currentSettings.customFilePath)
                    designatedFilePath = targetPath
                    val content = AgentSyncSettingsService.getInstance().getContent()
                    writeFile(targetPath, content)
                    lastMirroredContent = content
                }
                if (currentSettings.symlinksEnabled) {
                    updateSymlinks()
                }
            }
        })
    }

    private fun showMergeWindow(baseContent: String, localContent: String, incomingContent: String) {
        if (!isMergeInProgress.compareAndSet(false, true)) return

        ApplicationManager.getApplication().invokeLater({
            try {
                val outputDocument = EditorFactory.getInstance().createDocument(localContent)
                val mergeRequest = DiffRequestFactory.getInstance().createMergeRequest(
                    project?.takeUnless { it.isDisposed } ?: ProjectManager.getInstance().openProjects.firstOrNull(),
                    null,
                    outputDocument,
                    listOf(localContent, baseContent, incomingContent),
                    "Resolve AGENTS.md Sync Conflict",
                    listOf("Local AGENTS.md", "Base", "Synced AGENTS.md")
                ) { result ->
                    if (result != MergeResult.CANCEL) {
                        val mergedContent = outputDocument.text
                        val settings = AgentSyncSettingsService.getInstance()
                        val latestIncomingContent = settings.getContent()
                        if (latestIncomingContent == incomingContent) {
                            settings.updateContent(mergedContent, "Conflict Merge", "Merged local and Settings Sync changes")
                            val targetPath = resolvePath(settings.state.customFilePath)
                            if (settings.state.autoSyncToFile) {
                                writeFile(targetPath, mergedContent)
                                lastMirroredContent = mergedContent
                            }
                            isMergeInProgress.set(false)
                        } else {
                            isMergeInProgress.set(false)
                            showMergeWindow(incomingContent, mergedContent, latestIncomingContent)
                        }
                    } else {
                        isMergeInProgress.set(false)
                    }
                }
                DiffManager.getInstance().showMerge(
                    project?.takeUnless { it.isDisposed } ?: ProjectManager.getInstance().openProjects.firstOrNull(),
                    mergeRequest
                )
            } catch (e: Exception) {
                isMergeInProgress.set(false)
                LOG.warn("Could not open AGENTS.md conflict merge window", e)
            }
        }, ModalityState.any())
    }

    internal fun shouldImportLocalContent(state: AgentSyncState, localContent: String, localFileModifiedAt: Long): Boolean {
        if (!state.autoSyncFromFile) return false

        val stateHash = AgentHistorySnapshot.computeHash(state.content)
        val currentSnapshotTimestamp = state.history
            .firstOrNull { it.contentHash == stateHash }
            ?.timestamp

        return when {
            currentSnapshotTimestamp != null -> localFileModifiedAt > currentSnapshotTimestamp
            state.history.isEmpty() && state.content == AgentSyncState.DEFAULT_CONTENT -> localContent.isNotBlank()
            else -> false
        }
    }

    /**
     * Writes content to the local disk file safely.
     */
    fun writeFile(path: Path, content: String) {
        try {
            isWriting.set(true)
            val parent = path.parent
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent)
            }

            val currentFileContent = if (Files.exists(path)) Files.readString(path, Charsets.UTF_8) else null
            if (currentFileContent != content) {
                Files.writeString(path, content, Charsets.UTF_8)
                LOG.info("Updated mirrored AGENTS.md at $path")
            }
            if (path.toAbsolutePath().normalize() == designatedFilePath) {
                lastMirroredContent = content
            }
        } catch (e: Exception) {
            LOG.error("Failed to write AGENTS.md to $path", e)
        } finally {
            isWriting.set(false)
        }
    }

    /**
     * Updates symlinks for all enabled agent configurations pointing to designated AGENTS.md file.
     */
    fun updateSymlinks() {
        val settings = AgentSyncSettingsService.getInstance()
        val state = settings.state
        val designatedPath = resolvePath(state.customFilePath)

        // Make sure designated file exists
        if (!Files.exists(designatedPath)) {
            writeFile(designatedPath, settings.getContent())
        }

        for (config in state.agentSymlinks) {
            if (!config.enabled) continue
            val targetPath = resolvePath(config.targetPath)
            createOrUpdateSymlink(targetPath, designatedPath)
        }
    }

    /**
     * Creates or updates a symbolic link from targetPath to designatedPath.
     */
    fun createOrUpdateSymlink(targetPath: Path, designatedPath: Path): Boolean {
        val normalizedTarget = targetPath.toAbsolutePath().normalize()
        val normalizedDesignated = designatedPath.toAbsolutePath().normalize()

        if (normalizedTarget == normalizedDesignated) {
            return true // Source designated file itself
        }

        try {
            val parent = normalizedTarget.parent
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent)
            }

            if (Files.isSymbolicLink(normalizedTarget)) {
                try {
                    val currentTarget = Files.readSymbolicLink(normalizedTarget)
                    val resolvedTarget = normalizedTarget.parent?.resolve(currentTarget)?.normalize() ?: currentTarget.normalize()
                    if (resolvedTarget == normalizedDesignated) {
                        return true
                    }
                } catch (_: Exception) {}
                Files.deleteIfExists(normalizedTarget)
            } else if (Files.exists(normalizedTarget)) {
                // If it's a regular file, create a backup if non-empty and different
                try {
                    val existingContent = Files.readString(normalizedTarget, Charsets.UTF_8)
                    val designatedContent = if (Files.exists(normalizedDesignated)) Files.readString(normalizedDesignated, Charsets.UTF_8) else ""
                    if (existingContent.isNotBlank() && existingContent != designatedContent) {
                        val backupPath = Paths.get("${normalizedTarget}.backup")
                        Files.copy(normalizedTarget, backupPath, StandardCopyOption.REPLACE_EXISTING)
                        LOG.info("Created backup for existing file at $backupPath")
                    }
                } catch (e: Exception) {
                    LOG.warn("Could not check/backup existing file before symlinking at $normalizedTarget", e)
                }
                Files.deleteIfExists(normalizedTarget)
            }

            Files.createSymbolicLink(normalizedTarget, normalizedDesignated)
            LOG.info("Created symlink: $normalizedTarget -> $normalizedDesignated")
            return true
        } catch (e: Exception) {
            LOG.warn("Failed to create symlink at $normalizedTarget -> $normalizedDesignated. Falling back to copy.", e)
            try {
                if (Files.exists(normalizedDesignated)) {
                    Files.copy(normalizedDesignated, normalizedTarget, StandardCopyOption.REPLACE_EXISTING)
                }
            } catch (copyEx: Exception) {
                LOG.error("Failed fallback copy to $normalizedTarget", copyEx)
            }
            return false
        }
    }

    /**
     * Determines the current link status of an agent target path.
     */
    fun getSymlinkStatus(targetPath: Path, designatedPath: Path): String {
        val normalizedTarget = targetPath.toAbsolutePath().normalize()
        val normalizedDesignated = designatedPath.toAbsolutePath().normalize()

        if (normalizedTarget == normalizedDesignated) {
            return "Designated Shared File"
        }

        if (Files.isSymbolicLink(normalizedTarget)) {
            return try {
                val currentTarget = Files.readSymbolicLink(normalizedTarget)
                val resolvedTarget = normalizedTarget.parent?.resolve(currentTarget)?.normalize() ?: currentTarget.normalize()
                if (resolvedTarget == normalizedDesignated) {
                    "Linked"
                } else {
                    "Points to $currentTarget"
                }
            } catch (e: Exception) {
                "Broken Symlink"
            }
        }

        if (Files.exists(normalizedTarget)) {
            return "Regular File"
        }

        return "Not Created"
    }

    /**
     * Reloads content from the local disk file into state if changed.
     */
    fun reloadFromDisk(): Boolean {
        val settings = AgentSyncSettingsService.getInstance()
        val path = resolvePath(settings.state.customFilePath)
        if (!Files.exists(path)) return false

        return try {
            val content = Files.readString(path, Charsets.UTF_8)
            val localHash = AgentHistorySnapshot.computeHash(content)
            val stateHash = AgentHistorySnapshot.computeHash(settings.getContent())

            if (localHash != stateHash) {
                settings.updateContent(content, "Disk Reload", "Reloaded from disk at $path")
                true
            } else {
                false
            }
        } catch (e: Exception) {
            LOG.warn("Failed to reload AGENTS.md from $path", e)
            false
        }
    }

    /**
     * Gets the resolved java.io.File instance.
     */
    fun getLocalFile(): File {
        val settings = AgentSyncSettingsService.getInstance()
        return resolvePath(settings.state.customFilePath).toFile()
    }
}

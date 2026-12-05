package com.github.tpluscode.agentssync

import com.github.tpluscode.agentssync.model.AgentHistorySnapshot
import com.github.tpluscode.agentssync.model.AgentSyncState
import com.github.tpluscode.agentssync.service.AgentFileManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class AgentFileManagerTest {

    @Test
    fun `independent local and synchronized changes require a merge`() {
        assertTrue(AgentFileManager.hasContentConflict("# Base", "# Local", "# Synced"))
    }

    @Test
    fun `merge is not required when one side is unchanged or both sides agree`() {
        assertFalse(AgentFileManager.hasContentConflict("# Base", "# Base", "# Synced"))
        assertFalse(AgentFileManager.hasContentConflict("# Base", "# Local", "# Base"))
        assertFalse(AgentFileManager.hasContentConflict("# Base", "# Same", "# Same"))
        assertFalse(AgentFileManager.hasContentConflict(null, "# Local", "# Synced"))
    }

    @Test
    fun `startup merge base is the snapshot before current synchronized content`() {
        val base = "# Base"
        val current = "# Synced"
        val state = AgentSyncState(content = current).apply {
            history.add(AgentHistorySnapshot(timestamp = 2_000, content = current, contentHash = AgentHistorySnapshot.computeHash(current)))
            history.add(AgentHistorySnapshot(timestamp = 1_000, content = base, contentHash = AgentHistorySnapshot.computeHash(base)))
        }

        assertEquals(base, AgentFileManager.findStartupMergeBase(state))
        assertTrue(AgentFileManager.shouldMergeStartupContent(state, "# Local", 1_500))
        assertFalse(AgentFileManager.shouldMergeStartupContent(state, "# Local", 2_500))
    }

    @Test
    fun `test resolvePath expands tilde`() {
        val userHome = System.getProperty("user.home")
        val resolved = AgentFileManager.resolvePath("~/.junie/AGENTS.md")
        assertEquals(Path.of(userHome, ".junie", "AGENTS.md").toAbsolutePath().normalize(), resolved)
    }

    @Test
    fun `test resolvePath keeps absolute path unchanged`() {
        val absolutePath = "/tmp/custom/AGENTS.md"
        val resolved = AgentFileManager.resolvePath(absolutePath)
        assertEquals(Path.of(absolutePath).toAbsolutePath().normalize(), resolved)
    }

    @Test
    fun `stale local content does not overwrite newer synchronized content`() {
        val state = AgentSyncState(content = "# Laptop version").apply {
            history.add(
                AgentHistorySnapshot(
                    timestamp = 2_000,
                    content = content,
                    contentHash = AgentHistorySnapshot.computeHash(content)
                )
            )
        }

        assertFalse(AgentFileManager().shouldImportLocalContent(state, "# Stale local version", 1_000))
    }

    @Test
    fun `newer local content is imported over synchronized content`() {
        val state = AgentSyncState(content = "# Older synced version").apply {
            history.add(
                AgentHistorySnapshot(
                    timestamp = 1_000,
                    content = content,
                    contentHash = AgentHistorySnapshot.computeHash(content)
                )
            )
        }

        assertTrue(AgentFileManager().shouldImportLocalContent(state, "# New local version", 2_000))
    }

    @Test
    fun `newer empty local file is imported to clear synchronized content`() {
        val content = "# Synchronized version"
        val state = AgentSyncState(content = content).apply {
            history.add(
                AgentHistorySnapshot(
                    timestamp = 1_000,
                    content = content,
                    contentHash = AgentHistorySnapshot.computeHash(content)
                )
            )
        }

        assertTrue(AgentFileManager().shouldImportLocalContent(state, "", 2_000))
    }

    @Test
    fun `existing local content bootstraps a pristine state`() {
        assertTrue(
            AgentFileManager().shouldImportLocalContent(
                AgentSyncState(),
                "# Existing local guidelines",
                1_000
            )
        )
    }

    @Test
    fun `test writeFile creates directories and contents`(@TempDir tempDir: Path) {
        val fileManager = AgentFileManager()
        val targetPath = tempDir.resolve("sub/nested/AGENTS.md")
        val content = "# Test Guidelines Content"

        fileManager.writeFile(targetPath, content)

        assertTrue(Files.exists(targetPath))
        val readBack = Files.readString(targetPath, Charsets.UTF_8)
        assertEquals(content, readBack)
    }

    @Test
    fun `test createOrUpdateSymlink creates valid symlink and tracks status`(@TempDir tempDir: Path) {
        val fileManager = AgentFileManager()
        val designatedPath = tempDir.resolve("designated/AGENTS.md")
        val content = "# Global AGENTS.md Content"
        fileManager.writeFile(designatedPath, content)

        val claudeTargetPath = tempDir.resolve("claude/CLAUDE.md")
        val cursorTargetPath = tempDir.resolve("cursor/.cursorrules")

        assertEquals("Designated Shared File", fileManager.getSymlinkStatus(designatedPath, designatedPath))
        assertEquals("Not Created", fileManager.getSymlinkStatus(claudeTargetPath, designatedPath))

        // Create symlink
        val created = fileManager.createOrUpdateSymlink(claudeTargetPath, designatedPath)
        assertTrue(created)
        assertTrue(Files.exists(claudeTargetPath))
        assertTrue(Files.isSymbolicLink(claudeTargetPath))
        assertEquals("Linked", fileManager.getSymlinkStatus(claudeTargetPath, designatedPath))
        assertEquals(content, Files.readString(claudeTargetPath, Charsets.UTF_8))

        // Repeat call should be idempotent
        val repeated = fileManager.createOrUpdateSymlink(claudeTargetPath, designatedPath)
        assertTrue(repeated)
        assertEquals("Linked", fileManager.getSymlinkStatus(claudeTargetPath, designatedPath))

        // Test existing regular file backup and conversion to symlink
        fileManager.writeFile(cursorTargetPath, "# Existing Cursor Rules")
        assertEquals("Regular File", fileManager.getSymlinkStatus(cursorTargetPath, designatedPath))

        val converted = fileManager.createOrUpdateSymlink(cursorTargetPath, designatedPath)
        assertTrue(converted)
        assertTrue(Files.isSymbolicLink(cursorTargetPath))
        assertEquals("Linked", fileManager.getSymlinkStatus(cursorTargetPath, designatedPath))
        assertEquals(content, Files.readString(cursorTargetPath, Charsets.UTF_8))

        // Verify backup was created for non-empty existing content
        val backupFile = tempDir.resolve("cursor/.cursorrules.backup")
        assertTrue(Files.exists(backupFile))
        assertEquals("# Existing Cursor Rules", Files.readString(backupFile, Charsets.UTF_8))
    }
}

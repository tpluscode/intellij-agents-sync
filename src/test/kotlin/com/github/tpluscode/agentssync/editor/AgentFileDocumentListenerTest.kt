package com.github.tpluscode.agentssync.editor

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class AgentFileDocumentListenerTest {

    private val listener = AgentFileDocumentListener()

    @Test
    fun `same-named project file is not the configured global file`(@TempDir tempDir: Path) {
        Files.createDirectories(tempDir.resolve("global"))
        Files.createDirectories(tempDir.resolve("project"))
        val globalFile = Files.createFile(tempDir.resolve("global/AGENTS.md"))
        val projectFile = Files.createFile(tempDir.resolve("project/AGENTS.md"))

        assertFalse(listener.isGlobalFile(projectFile.toString(), globalFile.toFile()))
    }

    @Test
    fun `configured custom filename is recognized`(@TempDir tempDir: Path) {
        val globalFile = Files.createFile(tempDir.resolve("guidelines.md"))

        assertTrue(listener.isGlobalFile(globalFile.toString(), globalFile.toFile()))
    }

    @Test
    fun `normalized path to configured global file is recognized`(@TempDir tempDir: Path) {
        val globalFile = Files.createDirectories(tempDir.resolve("global")).resolve("guidelines.md")
        Files.createFile(globalFile)
        val normalizedAlias = tempDir.resolve("global/../global/guidelines.md")

        assertTrue(listener.isGlobalFile(normalizedAlias.toString(), globalFile.toFile()))
    }

    @Test
    fun `symlink alias to configured global file is recognized`(@TempDir tempDir: Path) {
        val globalFile = Files.createFile(tempDir.resolve("custom.md"))
        val alias = Files.createSymbolicLink(tempDir.resolve("alias.md"), globalFile)

        assertTrue(listener.isGlobalFile(alias.toString(), globalFile.toFile()))
    }

    @Test
    fun `same nonexistent path is recognized but different nonexistent path is not`(@TempDir tempDir: Path) {
        val globalFile = tempDir.resolve("custom.md")

        assertTrue(listener.isGlobalFile(globalFile.toString(), globalFile.toFile()))
        assertFalse(listener.isGlobalFile(tempDir.resolve("AGENTS.md").toString(), globalFile.toFile()))
    }
}
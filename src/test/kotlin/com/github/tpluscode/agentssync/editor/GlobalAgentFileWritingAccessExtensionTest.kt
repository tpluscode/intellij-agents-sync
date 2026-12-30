package com.github.tpluscode.agentssync.editor

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class GlobalAgentFileWritingAccessExtensionTest {

    private val extension = GlobalAgentFileWritingAccessExtension()

    @Test
    fun `configured global file is writable`(@TempDir tempDir: Path) {
        val globalFile = Files.createFile(tempDir.resolve("guidelines.md"))

        assertTrue(extension.isWritable(globalFile.toString(), true, globalFile.toFile()))
    }

    @Test
    fun `unrelated same-named file is not writable`(@TempDir tempDir: Path) {
        val globalFile = Files.createFile(tempDir.resolve("global/AGENTS.md").also { Files.createDirectories(it.parent) })
        val projectFile = Files.createFile(tempDir.resolve("project/AGENTS.md").also { Files.createDirectories(it.parent) })

        assertFalse(extension.isWritable(projectFile.toString(), true, globalFile.toFile()))
    }

    @Test
    fun `non-local file is not writable`(@TempDir tempDir: Path) {
        val globalFile = Files.createFile(tempDir.resolve("guidelines.md"))

        assertFalse(extension.isWritable(globalFile.toString(), false, globalFile.toFile()))
    }
}
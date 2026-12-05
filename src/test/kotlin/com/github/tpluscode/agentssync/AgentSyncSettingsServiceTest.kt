package com.github.tpluscode.agentssync

import com.github.tpluscode.agentssync.service.AgentSyncSettingsService
import com.intellij.openapi.components.SettingsCategory
import com.intellij.openapi.components.State
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AgentSyncSettingsServiceTest {

    @Test
    fun `settings state is included in Backup and Sync`() {
        val state = AgentSyncSettingsService::class.java.getAnnotation(State::class.java)

        assertEquals(SettingsCategory.TOOLS, state.category)
    }
}
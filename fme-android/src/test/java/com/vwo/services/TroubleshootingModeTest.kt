/**
 * Copyright (c) 2024-2026 Wingify Software Pvt. Ltd.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.vwo.services

import com.wingify.ServiceContainer
import com.wingify.models.Settings
import com.wingify.models.TroubleshootingConfiguration
import com.wingify.models.user.WingifyInitOptions
import com.wingify.services.SettingsManager
import com.wingify.services.TroubleshootingMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TroubleshootingModeTest {

    private val userUuid = "ABC"

    @Test
    fun `enabled when isEnabled is true and the uuid is listed`() {
        val mode = mode(isEnabled = true, userIds = listOf("abc"))

        assertTrue(mode.isEnabledForUuid(userUuid))
    }

    @Test
    fun `off when isEnabled is false or missing`() {
        assertFalse(mode(isEnabled = false, userIds = listOf(userUuid)).isEnabledForUuid(userUuid))
        assertFalse(mode(isEnabled = null, userIds = listOf(userUuid)).isEnabledForUuid(userUuid))
        assertFalse(mode(isEnabled = null, userIds = emptyList()).isEnabledForUuid(userUuid))
    }

    @Test
    fun `omitted or empty userIds includes every uuid`() {
        assertTrue(mode(isEnabled = true, userIds = null).isEnabledForUuid(userUuid))
        assertTrue(mode(isEnabled = true, userIds = emptyList()).isEnabledForUuid(null))
    }

    @Test
    fun `a listed uuid matches and an unknown uuid does not`() {
        val mode = mode(isEnabled = true, userIds = listOf(userUuid))

        assertFalse(mode.isEnabledForUuid("other"))
    }

    @Test
    fun `a missing uuid sends when userIds is a non-empty list`() {
        val mode = mode(isEnabled = true, userIds = listOf(userUuid))

        assertTrue(mode.isEnabledForUuid(null))
        assertTrue(mode.isEnabledForUuid(""))
    }

    @Test
    fun `a missing uuid is skipped when troubleshooting is off`() {
        val mode = mode(isEnabled = false, userIds = listOf(userUuid))

        assertFalse(mode.isEnabledForUuid(null))
    }

    @Test
    fun `missing configuration is off`() {
        val mode = TroubleshootingMode(settings = null)

        assertFalse(mode.isEnabledForUuid(userUuid))
    }

    @Test
    fun `enabledAt in the past does not turn the mode off`() {
        val settings = Settings().apply {
            troubleshooting = TroubleshootingConfiguration().apply {
                isEnabled = true
                enabledAt = 1_600_000_000L
                userIds = listOf(userUuid)
            }
        }

        assertTrue(TroubleshootingMode(settings).isEnabledForUuid(userUuid))
    }

    @Test
    fun `service container requires isEnabled and a satisfied user rule`() {
        val listed = settings(isEnabled = true, userIds = listOf(userUuid))
        val disabled = settings(isEnabled = false, userIds = listOf(userUuid))
        val openToAll = settings(isEnabled = true, userIds = emptyList())
        val omittedUsers = settings(isEnabled = true, userIds = null)

        assertTrue(container(listed).isTroubleshootingEnabledForUuid(userUuid))
        assertFalse(container(listed).isTroubleshootingEnabledForUuid("other"))
        assertTrue(container(listed).isTroubleshootingEnabledForUuid(null))
        assertFalse(container(disabled).isTroubleshootingEnabledForUuid(userUuid))
        assertTrue(container(openToAll).isTroubleshootingEnabledForUuid(null))
        assertTrue(container(omittedUsers).isTroubleshootingEnabledForUuid(userUuid))
        assertFalse(container(Settings()).isTroubleshootingEnabledForUuid(userUuid))
    }

    private fun mode(isEnabled: Boolean?, userIds: List<String>?): TroubleshootingMode {
        return TroubleshootingMode(settings(isEnabled, userIds))
    }

    private fun settings(isEnabled: Boolean?, userIds: List<String>?): Settings {
        return Settings().apply { troubleshooting = configuration(isEnabled, userIds) }
    }

    private fun configuration(isEnabled: Boolean?, userIds: List<String>?): TroubleshootingConfiguration {
        return TroubleshootingConfiguration().apply {
            this.isEnabled = isEnabled
            this.userIds = userIds
        }
    }

    private fun container(settings: Settings): ServiceContainer {
        val options = WingifyInitOptions().apply { accountId = 123 }
        return ServiceContainer(SettingsManager(options), options, settings, null)
    }
}

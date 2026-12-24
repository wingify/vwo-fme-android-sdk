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
package com.vwo.models

import com.google.gson.Gson
import com.wingify.models.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TroubleshootingConfigurationTest {

    private val gson = Gson()

    @Test
    fun `parses isEnabled enabledAt and listed userIds`() {
        val settings = gson.fromJson(
            """{"troubleshooting":{"isEnabled":true,"enabledAt":1797398564,"userIds":["ABC"]}}""",
            Settings::class.java,
        )

        assertEquals(true, settings.troubleshooting?.isEnabled)
        assertEquals(1797398564L, settings.troubleshooting?.enabledAt)
        assertEquals(listOf("ABC"), settings.troubleshooting?.userIds)
    }

    @Test
    fun `parses omitted userIds and a numeric string enabledAt`() {
        val settings = gson.fromJson(
            """{"troubleshooting":{"isEnabled":true,"enabledAt":"1797398221"}}""",
            Settings::class.java,
        )

        assertEquals(true, settings.troubleshooting?.isEnabled)
        assertEquals(1797398221L, settings.troubleshooting?.enabledAt)
        assertNull(settings.troubleshooting?.userIds)
    }

    @Test
    fun `missing troubleshooting and a bad or null userIds stay null`() {
        val missing = gson.fromJson("""{"accountId":1}""", Settings::class.java)
        assertNull(missing.troubleshooting)

        val invalidTime = gson.fromJson(
            """{"troubleshooting":{"isEnabled":true,"enabledAt":"not-a-time"}}""",
            Settings::class.java,
        )
        assertNull(invalidTime.troubleshooting?.enabledAt)

        val missingUserIds = gson.fromJson(
            """{"troubleshooting":{"isEnabled":true,"enabledAt":1797398221}}""",
            Settings::class.java,
        )
        assertNull(missingUserIds.troubleshooting?.userIds)

        val nullUserIds = gson.fromJson(
            """{"troubleshooting":{"isEnabled":true,"userIds":null}}""",
            Settings::class.java,
        )
        assertNull(nullUserIds.troubleshooting?.userIds)
        assertTrue(nullUserIds.troubleshooting?.isEnabled == true)
    }
}

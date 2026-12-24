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
package com.wingify.utils

import com.wingify.enums.DebuggerCategoryEnum
import com.wingify.enums.LogLevelEnum
import com.wingify.models.TroubleshootingConfiguration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TroubleshootingEventTest {

    @Test
    fun `debug props contain msg_t msg lt debug and cg troubleshooting`() {
        val props = troubleshootingEventMap(
            key = "API_CALLED",
            message = "getFlag called",
            data = null,
            metadata = null,
            level = LogLevelEnum.DEBUG,
        )

        assertEquals("API_CALLED", props["msg_t"])
        assertEquals("getFlag called", props["msg"])
        assertEquals("debug", props["lt"])
        assertEquals(DebuggerCategoryEnum.TROUBLESHOOTING.key, props["cg"])
    }

    @Test
    fun `info props set lt to info`() {
        val props = troubleshootingEventMap(
            key = "SETTINGS_FETCH_SUCCESS",
            message = "initialized",
            data = null,
            metadata = null,
            level = LogLevelEnum.INFO,
        )

        assertEquals("info", props["lt"])
    }

    @Test
    fun `copies an uuid and sId without inventing uuid`() {
        val sessionId = 1_700_000_000L
        val withUuid = troubleshootingEventMap(
            key = "API_CALLED",
            message = "msg",
            data = emptyMap(),
            metadata = mapOf("an" to "getFlag", "uuid" to "ABC123", "sId" to sessionId),
            level = LogLevelEnum.DEBUG,
        )

        assertEquals("getFlag", withUuid["an"])
        assertEquals("ABC123", withUuid["uuid"])
        assertEquals(sessionId, withUuid["sId"])
        assertTrue(withUuid["sId"] is Long)

        val withoutUuid = troubleshootingEventMap(
            key = "API_CALLED",
            message = "msg",
            data = emptyMap(),
            metadata = mapOf("an" to "init"),
            level = LogLevelEnum.DEBUG,
        )

        assertFalse(withoutUuid.containsKey("uuid"))
    }

    @Test
    fun `metadata uuid wins over data uuid`() {
        val props = troubleshootingEventMap(
            key = "API_CALLED",
            message = "msg",
            data = mapOf("uuid" to "HASH_BOB", "apiName" to "getFlag"),
            metadata = mapOf("uuid" to "HASH_ALICE", "an" to "getFlag"),
            level = LogLevelEnum.DEBUG,
        )

        assertEquals("HASH_ALICE", props["uuid"])
        assertEquals("getFlag", props["apiName"])
        assertEquals("getFlag", props["an"])
    }

    @Test
    fun `dispatch with null config does not send`() {
        val sent = mutableListOf<Map<String, Any>>()
        val props = troubleshootingEventMap(
            key = "API_CALLED",
            message = "getFlag called",
            data = null,
            metadata = mapOf("uuid" to "ABC123"),
            level = LogLevelEnum.DEBUG,
        )

        dispatchTroubleshootingLog(null, "ABC123", props) { sent.add(it) }

        assertTrue(sent.isEmpty())
    }

    @Test
    fun `dispatch with allowed user sends the map once`() {
        val sent = mutableListOf<Map<String, Any>>()
        val config = TroubleshootingConfiguration().apply {
            isEnabled = true
            userIds = emptyList()
        }
        val props = troubleshootingEventMap(
            key = "API_CALLED",
            message = "getFlag called",
            data = null,
            metadata = mapOf("an" to "getFlag", "uuid" to "ABC123", "sId" to 1L),
            level = LogLevelEnum.DEBUG,
        )

        dispatchTroubleshootingLog(config, "ABC123", props) { sent.add(it) }

        assertEquals(listOf(props), sent)
        assertEquals("troubleshooting", sent[0]["cg"])
        assertEquals("debug", sent[0]["lt"])
    }

    @Test
    fun `dispatch with missing uuid still sends when userIds is listed`() {
        val sent = mutableListOf<Map<String, Any>>()
        val config = TroubleshootingConfiguration().apply {
            isEnabled = true
            userIds = listOf("ABC123")
        }
        val props = troubleshootingEventMap(
            key = "CLIENT_INITIALIZED",
            message = "initialized",
            data = null,
            metadata = mapOf("an" to "init"),
            level = LogLevelEnum.INFO,
        )

        dispatchTroubleshootingLog(config, null, props) { sent.add(it) }

        assertEquals(listOf(props), sent)
        assertFalse(sent[0].containsKey("uuid"))
    }
}

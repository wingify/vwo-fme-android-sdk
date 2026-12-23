/*
 * Copyright (c) 2024-2026 Wingify Software Pvt. Ltd.
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package com.vwo.models

import com.wingify.models.Feature
import com.wingify.models.Metric
import com.wingify.models.Settings
import com.wingify.models.isEventRetired
import com.wingify.models.isFlagRetired
import com.wingify.models.schemas.SettingsSchema
import com.wingify.utils.GsonUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RetiredFlagsTest {

    private val standardMap = mapOf(
        "f1" to listOf("e1", "e2", "e3"),
        "f2" to listOf("e2"),
    )

    private fun settings(
        retired: Map<String, List<String>>? = standardMap,
        features: List<Feature> = emptyList(),
    ) = Settings().apply {
        version = 1
        accountId = 1
        campaigns = emptyList()
        this.features = features
        retiredFlagKeys = retired
    }

    @Test
    fun `isFlagRetired when key present including empty event list`() {
        assertTrue(settings().isFlagRetired("f1"))
        assertTrue(settings().isFlagRetired("f2"))
        assertTrue(settings(retired = mapOf("f1" to emptyList())).isFlagRetired("f1"))
    }

    @Test
    fun `isFlagRetired false when map missing empty or unknown key`() {
        assertFalse(settings(retired = null).isFlagRetired("f1"))
        assertFalse(settings(retired = emptyMap()).isFlagRetired("f1"))
        assertFalse(settings().isFlagRetired("unknown"))
    }

    @Test
    fun `isEventRetired honors shared events across flags`() {
        val s = settings()
        assertTrue(s.isEventRetired("e1"))
        assertTrue(s.isEventRetired("e3"))
        assertTrue(s.isEventRetired("e2"))
        assertFalse(s.isEventRetired("unknown"))
        assertFalse(settings(retired = null).isEventRetired("e1"))
    }

    @Test
    fun gsonRoundTripObjectMap() {
        val json = """
            {
              "version": 1,
              "accountId": 1,
              "campaigns": [],
              "features": [],
              "retiredFlagKeys": {
                "f1": ["e1", "e2", "e3"],
                "f2": ["e2"]
              }
            }
        """.trimIndent()
        val parsed = GsonUtil.gson.fromJson(json, Settings::class.java)
        assertEquals(standardMap, parsed.retiredFlagKeys)
    }

    @Test
    fun gsonFailOpenMalformedRetiredFlagKeys() {
        val cases = listOf(
            """{"version":1,"accountId":1,"campaigns":[],"features":[]}""",
            """{"version":1,"accountId":1,"campaigns":[],"features":[],"retiredFlagKeys":null}""",
            """{"version":1,"accountId":1,"campaigns":[],"features":[],"retiredFlagKeys":{}}""",
            """{"version":1,"accountId":1,"campaigns":[],"features":[],"retiredFlagKeys":[{"f1":["e1"]}]}""",
            """{"version":1,"accountId":1,"campaigns":[],"features":[],"retiredFlagKeys":"oops"}""",
            """{"version":1,"accountId":1,"campaigns":[],"features":[],"retiredFlagKeys":{"f1":123,"f2":["e2",42,"e2"]}}""",
        )
        val schema = SettingsSchema()
        cases.forEach { json ->
            val parsed = GsonUtil.gson.fromJson(json, Settings::class.java)
            assertTrue(schema.isSettingsValid(parsed))
        }
        val numericEvents = GsonUtil.gson.fromJson(cases.last(), Settings::class.java)
        assertEquals(mapOf("f1" to emptyList<String>(), "f2" to listOf("e2", "e2")), numericEvents.retiredFlagKeys)
        assertNull(
            GsonUtil.gson.fromJson(cases[1], Settings::class.java).retiredFlagKeys,
        )
        assertEquals(
            emptyMap<String, List<String>>(),
            GsonUtil.gson.fromJson(cases[4], Settings::class.java).retiredFlagKeys,
        )
    }

    @Test
    fun `settings with retiredFlagKeys still pass schema when otherwise valid`() {
        val metric = Metric().apply {
            id = 1
            type = "CUSTOM_GOAL"
            identifier = "e1_live"
        }
        val feature = Feature().apply {
            key = "navigationChanges"
            id = 1
            status = "ON"
            name = "Navigation"
            type = "FEATURE_FLAG"
            metrics = listOf(metric)
        }
        val s = settings(features = listOf(feature))
        assertTrue(SettingsSchema().isSettingsValid(s))
    }
}
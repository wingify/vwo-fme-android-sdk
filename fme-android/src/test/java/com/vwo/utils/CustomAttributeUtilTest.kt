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
package com.vwo.utils

import com.wingify.models.Settings
import com.wingify.models.user.WingifyUserContext
import com.wingify.utils.CustomAttributeUtil
import com.wingify.utils.GsonUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Allow-list resolution, settings JSON shapes, and Gson decoding for custom attributes.
 */
class CustomAttributeUtilTest {

    @Test
    fun `resolve when allow list missing keeps all provided`() {
        val provided = mapOf<String, Any>("plan" to "pro", "tier" to 1)
        val resolved = CustomAttributeUtil.resolve(provided, allowedKeys = null)
        assertEquals(2, resolved.size)
        assertEquals("pro", resolved["plan"])
        assertEquals(1, resolved["tier"])
    }

    @Test
    fun `resolve filters to allowed keys`() {
        val provided = mapOf<String, Any>("plan" to "pro", "unknown" to "x")
        val resolved = CustomAttributeUtil.resolve(
            provided = provided,
            allowedKeys = listOf("plan"),
            userId = "user-1"
        )
        assertEquals(1, resolved.size)
        assertEquals("pro", resolved["plan"])
        assertNull(resolved["unknown"])
    }

    @Test
    fun `resolve keeps subset when context has fewer keys than settings`() {
        val provided = mapOf<String, Any>("a" to "1", "b" to "2")
        val resolved = CustomAttributeUtil.resolve(
            provided = provided,
            allowedKeys = listOf("a", "b", "c"),
            userId = "user-1"
        )
        assertEquals(2, resolved.size)
        assertEquals("1", resolved["a"])
        assertEquals("2", resolved["b"])
        assertNull(resolved["c"])
    }

    @Test
    fun `resolve keeps settings keys when context has extra keys`() {
        val provided = mapOf<String, Any>(
            "a" to "1",
            "b" to "2",
            "extra1" to "x",
            "extra2" to "y"
        )
        val resolved = CustomAttributeUtil.resolve(
            provided = provided,
            allowedKeys = listOf("a", "b"),
            userId = "user-1"
        )
        assertEquals(2, resolved.size)
        assertEquals("1", resolved["a"])
        assertEquals("2", resolved["b"])
        assertNull(resolved["extra1"])
        assertNull(resolved["extra2"])
    }

    @Test
    fun `resolvedCustomAttributes from context and settings`() {
        val context = WingifyUserContext().apply {
            id = "user-1"
            customAttributes = mutableMapOf("a" to "1", "extra" to "x")
        }
        val settings = Settings().apply { customAttributeKeys = listOf("a") }

        val resolved = CustomAttributeUtil.resolvedCustomAttributes(context, settings)
        assertEquals(1, resolved.size)
        assertEquals("1", resolved["a"])
    }

    @Test
    fun `parseAttributeKeys from string array`() {
        val keys = CustomAttributeUtil.parseAttributeKeys(listOf("a", "b"))
        assertEquals(listOf("a", "b").sorted(), keys?.sorted())
    }

    @Test
    fun `parseAttributeKeys from object array`() {
        val raw = listOf(
            mapOf("key" to "attr_key"),
            mapOf("name" to "attr_name")
        )
        val keys = CustomAttributeUtil.parseAttributeKeys(raw)
        assertEquals(setOf("attr_key", "attr_name"), keys?.toSet())
    }

    @Test
    fun `parseAttributeKeys from dictionary`() {
        val keys = CustomAttributeUtil.parseAttributeKeys(
            mapOf("cus_attr" to mapOf("type" to "string"))
        )
        assertEquals(listOf("cus_attr"), keys)
    }

    @Test
    fun `settings decodes customAttributes string array`() {
        val settings = GsonUtil.gson.fromJson(
            """{"features":[],"customAttributes":["attr_a","attr_b"]}""",
            Settings::class.java
        )
        assertEquals(setOf("attr_a", "attr_b"), settings.customAttributeKeys?.toSet())
    }

    @Test
    fun `settings decodes customAttributes object array`() {
        val settings = GsonUtil.gson.fromJson(
            """{"features":[],"customAttributes":[{"key":"attr_key"},{"name":"attr_name"}]}""",
            Settings::class.java
        )
        assertEquals(setOf("attr_key", "attr_name"), settings.customAttributeKeys?.toSet())
    }

    @Test
    fun `settings decodes customAttributes keyed map`() {
        val settings = GsonUtil.gson.fromJson(
            """{"features":[],"customAttributes":{"plan":{"type":"string"},"tier":{"type":"number"}}}""",
            Settings::class.java
        )
        assertEquals(setOf("plan", "tier"), settings.customAttributeKeys?.toSet())
    }

    @Test
    fun `settings missing customAttributes stays null`() {
        val settings = GsonUtil.gson.fromJson("""{"features":[]}""", Settings::class.java)
        assertNull(settings.customAttributeKeys)
        assertTrue(settings.features.isEmpty())
    }
}

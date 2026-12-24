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
package com.vwo.packages.segmentation_evaluator.evaluators

import com.wingify.ServiceContainer
import com.wingify.WingifyClient
import com.wingify.models.Settings
import com.wingify.models.user.WingifyInitOptions
import com.wingify.models.user.WingifyUserContext
import com.wingify.packages.segmentation_evaluator.evaluators.SegmentEvaluator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Pre-segmentation for `custom_attribute`, including combined `custom_variable` leaves.
 */
class CustomAttributeSegmentationTest {

    private lateinit var evaluator: SegmentEvaluator

    @Before
    fun setUp() {
        evaluator = SegmentEvaluator(
            ServiceContainer(
                settingsManager = null,
                options = WingifyInitOptions(),
                settings = null,
                loggerService = null
            )
        )
    }

    @Test
    fun `custom attribute operator passes with matching value`() {
        prepare(
            customAttributes = mutableMapOf("cus_attr_name" to "cus_attribute_value"),
            allowedKeys = listOf("cus_attr_name")
        )
        val dsl = dsl("""{"custom_attribute":{"cus_attr_name":"cus_attribute_value"}}""")
        assertTrue(evaluator.isSegmentationValid(dsl, emptyMap()))
    }

    @Test
    fun `custom attribute operator fails when key missing from context`() {
        prepare(customAttributes = mutableMapOf(), allowedKeys = listOf("cus_attr_name"))
        val dsl = dsl("""{"custom_attribute":{"cus_attr_name":"cus_attribute_value"}}""")
        assertFalse(evaluator.isSegmentationValid(dsl, emptyMap()))
    }

    @Test
    fun `custom attribute ignores custom variables bag`() {
        prepare(
            customVariables = mutableMapOf("cus_attr_name" to "cus_attribute_value"),
            customAttributes = mutableMapOf()
        )
        val dsl = dsl("""{"custom_attribute":{"cus_attr_name":"cus_attribute_value"}}""")
        assertFalse(evaluator.isSegmentationValid(dsl, evaluator.context!!.customVariables))
    }

    @Test
    fun `both custom variable and custom attribute must pass when present together`() {
        prepare(
            customVariables = mutableMapOf("cus_variable_name" to "cus_variable_value"),
            customAttributes = mutableMapOf("cus_attr_name" to "cus_attribute_value")
        )
        val dsl = dsl(
            """{"custom_variable":{"cus_variable_name":"cus_variable_value"},"custom_attribute":{"cus_attr_name":"cus_attribute_value"}}"""
        )
        assertTrue(evaluator.isSegmentationValid(dsl, evaluator.context!!.customVariables))
    }

    @Test
    fun `both operators fail when custom variable does not match`() {
        prepare(
            customVariables = mutableMapOf("cus_variable_name" to "wrong"),
            customAttributes = mutableMapOf("cus_attr_name" to "cus_attribute_value")
        )
        val dsl = dsl(
            """{"custom_variable":{"cus_variable_name":"cus_variable_value"},"custom_attribute":{"cus_attr_name":"cus_attribute_value"}}"""
        )
        assertFalse(evaluator.isSegmentationValid(dsl, evaluator.context!!.customVariables))
    }

    @Test
    fun `both operators fail when custom attribute does not match`() {
        prepare(
            customVariables = mutableMapOf("cus_variable_name" to "cus_variable_value"),
            customAttributes = mutableMapOf("cus_attr_name" to "wrong")
        )
        val dsl = dsl(
            """{"custom_variable":{"cus_variable_name":"cus_variable_value"},"custom_attribute":{"cus_attr_name":"cus_attribute_value"}}"""
        )
        assertFalse(evaluator.isSegmentationValid(dsl, evaluator.context!!.customVariables))
    }

    @Test
    fun `invalid attribute key is excluded from resolved bag`() {
        prepare(
            customAttributes = mutableMapOf("cus_attr_name" to "ok", "not_allowed" to "x"),
            allowedKeys = listOf("cus_attr_name")
        )
        val validDsl = dsl("""{"custom_attribute":{"cus_attr_name":"ok"}}""")
        val invalidDsl = dsl("""{"custom_attribute":{"not_allowed":"x"}}""")
        assertTrue(evaluator.isSegmentationValid(validDsl, emptyMap()))
        assertFalse(evaluator.isSegmentationValid(invalidDsl, emptyMap()))
    }

    @Test
    fun `custom attribute allows subset of settings keys`() {
        prepare(
            customAttributes = mutableMapOf("a" to "1", "b" to "2"),
            allowedKeys = listOf("a", "b", "c")
        )
        val matchingDsl = dsl("""{"custom_attribute":{"a":"1"}}""")
        val missingKeyDsl = dsl("""{"custom_attribute":{"c":"3"}}""")
        assertEquals(2, evaluator.resolvedCustomAttributesBag.size)
        assertTrue(evaluator.isSegmentationValid(matchingDsl, emptyMap()))
        assertFalse(evaluator.isSegmentationValid(missingKeyDsl, emptyMap()))
    }

    @Test
    fun `custom attribute evaluates when context has extra keys beyond settings`() {
        prepare(
            customAttributes = mutableMapOf(
                "a" to "1",
                "b" to "2",
                "extra1" to "x",
                "extra2" to "y"
            ),
            allowedKeys = listOf("a", "b")
        )
        val matchingDsl = dsl(
            """{"and":[{"custom_attribute":{"a":"1"}},{"custom_attribute":{"b":"2"}}]}"""
        )
        val nonMatchingDsl = dsl("""{"custom_attribute":{"a":"wrong"}}""")
        assertEquals(2, evaluator.resolvedCustomAttributesBag.size)
        assertTrue(evaluator.isSegmentationValid(matchingDsl, emptyMap()))
        assertFalse(evaluator.isSegmentationValid(nonMatchingDsl, emptyMap()))
    }

    /**
     * Installs context/settings on [evaluator] and caches the resolved custom-attribute bag.
     *
     * @param customVariables Values used for `custom_variable` operands.
     * @param customAttributes Values used for `custom_attribute` operands.
     * @param allowedKeys Settings allow-list; null accepts all provided keys.
     */
    private fun prepare(
        customVariables: MutableMap<String, Any> = HashMap(),
        customAttributes: MutableMap<String, Any> = HashMap(),
        allowedKeys: List<String>? = null
    ) {
        evaluator.context = WingifyUserContext().apply {
            id = "user-1"
            this.customVariables = customVariables
            this.customAttributes = customAttributes
        }
        evaluator.settings = allowedKeys?.let { Settings().apply { customAttributeKeys = it } }
        evaluator.prepareResolvedCustomAttributes()
    }

    private fun dsl(json: String) = WingifyClient.objectMapper.readTree(json)
}

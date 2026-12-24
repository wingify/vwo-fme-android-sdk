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

import com.wingify.ServiceContainer
import com.wingify.enums.EventEnum
import com.wingify.models.Settings
import com.wingify.models.user.WingifyInitOptions
import com.wingify.models.user.WingifyUserContext
import com.wingify.utils.NetworkUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Post-segmentation: allow-listed custom attributes on `vwo_variationShown` visitor props.
 */
class CustomAttributePostSegmentationTest {

    @Test
    fun `variation shown visitor props include allow listed custom attributes`() {
        val serviceContainer = ServiceContainer(
            settingsManager = null,
            options = WingifyInitOptions().apply {
                sdkKey = "sdk-key"
                accountId = 123
            },
            settings = null,
            loggerService = null
        )
        val settings = Settings().apply {
            accountId = 123
            customAttributeKeys = listOf("cus_attr_name")
        }
        val context = WingifyUserContext().apply {
            id = "user-1"
            customAttributes = mutableMapOf(
                "cus_attr_name" to "cus_attribute_value",
                "extra" to "x"
            )
        }

        val payload = NetworkUtil.getTrackUserPayloadData(
            settings,
            context,
            "user-1",
            EventEnum.VWO_VARIATION_SHOWN.value,
            1,
            1,
            null,
            null,
            null,
            serviceContainer
        )

        val props = visitorProps(payload)
        assertEquals("cus_attribute_value", props["cus_attr_name"])
        assertFalse(props.containsKey("extra"))
    }

    /** Extracts `d.visitor.props` from an event-arch payload map. */
    @Suppress("UNCHECKED_CAST")
    private fun visitorProps(payload: Map<String, Any>): Map<String, Any> {
        val d = payload["d"] as Map<String, Any>
        val visitor = d["visitor"] as Map<String, Any>
        return visitor["props"] as Map<String, Any>
    }
}

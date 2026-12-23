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
package com.wingify.models

import com.google.gson.JsonDeserializationContext
import com.google.gson.JsonDeserializer
import com.google.gson.JsonElement
import java.lang.reflect.Type

/**
 * Tolerant deserializer for DaCDN `retiredFlagKeys` (flag key → event names).
 * Never fails settings parse; malformed payloads fail open.
 */
internal class RetiredFlagKeysAdapter : JsonDeserializer<Map<String, List<String>>?> {
    override fun deserialize(
        json: JsonElement?,
        typeOfT: Type?,
        context: JsonDeserializationContext?,
    ): Map<String, List<String>>? {
        if (json == null || json.isJsonNull) return null
        if (!json.isJsonObject) return emptyMap()
        val obj = json.asJsonObject
        if (obj.size() == 0) return null
        val result = linkedMapOf<String, List<String>>()
        for ((key, value) in obj.entrySet()) {
            result[key] = parseEventNames(value)
        }
        return result
    }

    private fun parseEventNames(value: JsonElement): List<String> {
        if (!value.isJsonArray) return emptyList()
        return value.asJsonArray.mapNotNull { element ->
            if (element.isJsonPrimitive && element.asJsonPrimitive.isString) {
                element.asString
            } else {
                null
            }
        }
    }
}
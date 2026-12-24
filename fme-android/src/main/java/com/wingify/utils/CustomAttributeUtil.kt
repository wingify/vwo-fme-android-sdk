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

import com.google.gson.JsonDeserializationContext
import com.google.gson.JsonDeserializer
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.wingify.ServiceContainer
import com.wingify.models.Settings
import com.wingify.models.user.WingifyUserContext
import com.vwo.packages.logger.enums.LogLevelEnum
import com.wingify.services.LoggerService
import java.lang.reflect.Type

/**
 * Helpers for account-level custom attributes used in pre/post segmentation.
 *
 * Keys should match the allow-list received in settings (`customAttributes`). Validated
 * values are automatically attached to `vwo_variationShown` for post-segmentation.
 *
 * When settings provide an allow-list, only intersecting keys are kept; unknown keys
 * are dropped and a warning is logged. Missing settings keys in context are fine.
 */
internal object CustomAttributeUtil {

    /**
     * Intersects caller-provided custom attributes with the account allow-list.
     *
     * When [allowedKeys] is null (field not yet present in settings), all [provided]
     * attributes are accepted so the SDK stays forward-compatible during rollout.
     * Unknown keys are dropped and a warning is logged when an allow-list is present.
     *
     * @param provided Attributes from [WingifyUserContext.customAttributes].
     * @param allowedKeys Keys from settings `customAttributes`, or null if absent.
     * @param userId Included in the invalid-key warning; unused otherwise.
     * @param serviceContainer Logger container for the warning; may be null in tests.
     * @return Allowed attributes only; empty when [provided] is empty.
     */
    fun resolve(
        provided: Map<String, Any>,
        allowedKeys: List<String>?,
        userId: String? = null,
        serviceContainer: ServiceContainer? = null
    ): Map<String, Any> {
        if (provided.isEmpty()) return emptyMap()
        if (allowedKeys == null) return provided

        val allowedSet = allowedKeys.toSet()
        val resolved = mutableMapOf<String, Any>()
        val invalidKeys = mutableListOf<String>()

        for ((key, value) in provided) {
            if (allowedSet.contains(key)) {
                resolved[key] = value
            } else {
                invalidKeys.add(key)
            }
        }

        if (invalidKeys.isNotEmpty()) {
            LoggerService.log(
                LogLevelEnum.WARN,
                "INVALID_CUSTOM_ATTRIBUTES",
                mapOf<String?, String?>(
                    "userId" to (userId ?: ""),
                    "keys" to invalidKeys.joinToString(",")
                ),
                serviceContainer
            )
        }

        return resolved
    }

    /**
     * Resolves [WingifyUserContext.customAttributes] against [Settings.customAttributeKeys].
     *
     * @param context User context; null yields an empty map.
     * @param settings Account settings; a null allow-list accepts all provided keys.
     * @param serviceContainer Logger container for invalid-key warnings.
     * @return Allow-listed attributes, or all provided attributes when the allow-list is missing.
     */
    fun resolvedCustomAttributes(
        context: WingifyUserContext?,
        settings: Settings?,
        serviceContainer: ServiceContainer? = null
    ): Map<String, Any> {
        if (context == null) return emptyMap()
        return resolve(
            provided = context.customAttributes,
            allowedKeys = settings?.customAttributeKeys,
            userId = context.id,
            serviceContainer = serviceContainer
        )
    }

    /**
     * Decodes settings `customAttributes` into a flat list of attribute keys.
     *
     * Accepted shapes: string array, object array with `key`/`name`, or a keyed map.
     *
     * @param raw Gson [JsonElement], [List], or [Map] from settings JSON.
     * @return Attribute keys, or null when [raw] is null or an unrecognized shape.
     */
    fun parseAttributeKeys(raw: Any?): List<String>? {
        if (raw == null) return null
        if (raw is JsonElement) return parseFromJson(raw)
        if (raw is List<*>) return parseFromList(raw)
        if (raw is Map<*, *>) return raw.keys.mapNotNull { it as? String }
        return null
    }

    /**
     * Parses a Gson JSON array (strings or `{key}`/`{name}` objects) or object into keys.
     *
     * @param json Settings `customAttributes` node.
     * @return Flattened keys, or null for null/unrecognized JSON.
     */
    private fun parseFromJson(json: JsonElement): List<String>? {
        if (json.isJsonNull) return null
        if (json.isJsonArray) {
            val array = json.asJsonArray
            if (array.all { it.isJsonPrimitive && it.asJsonPrimitive.isString }) {
                return array.map { it.asString }
            }
            if (array.all { it.isJsonObject }) {
                val keys = array.mapNotNull { stringMember(it.asJsonObject, "key")
                    ?: stringMember(it.asJsonObject, "name") }
                return keys.ifEmpty { null }
            }
            return null
        }
        if (json.isJsonObject) {
            return json.asJsonObject.keySet().toList()
        }
        return null
    }

    /**
     * Parses a Kotlin list of strings or maps (`key`/`name`) into attribute keys.
     *
     * @param raw Decoded list from settings or tests.
     * @return Flattened keys, or null when the list mix/shape is unrecognized.
     */
    private fun parseFromList(raw: List<*>): List<String>? {
        if (raw.all { it is String }) {
            return raw.filterIsInstance<String>()
        }
        if (raw.all { it is Map<*, *> }) {
            val keys = raw.mapNotNull { item ->
                val map = item as Map<*, *>
                (map["key"] as? String) ?: (map["name"] as? String)
            }
            return keys.ifEmpty { null }
        }
        return null
    }

    private fun stringMember(obj: JsonObject, name: String): String? {
        val value = obj.get(name) ?: return null
        return if (value.isJsonPrimitive && value.asJsonPrimitive.isString) value.asString else null
    }
}

/**
 * Gson adapter for settings `customAttributes` (string[], object[], or keyed map).
 */
internal class CustomAttributeKeysAdapter : JsonDeserializer<List<String>> {
    /**
     * Flattens the settings `customAttributes` JSON node into a list of keys.
     *
     * @param json Settings `customAttributes` node.
     * @param typeOfT Target type (`List<String>`).
     * @param context Gson deserialization context.
     * @return Flattened key list, or null when the node is missing or unrecognized.
     */
    override fun deserialize(
        json: JsonElement,
        typeOfT: Type,
        context: JsonDeserializationContext
    ): List<String>? {
        return CustomAttributeUtil.parseAttributeKeys(json)
    }
}

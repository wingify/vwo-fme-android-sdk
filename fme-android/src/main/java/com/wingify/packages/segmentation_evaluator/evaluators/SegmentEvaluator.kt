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
package com.wingify.packages.segmentation_evaluator.evaluators

import com.wingify.ServiceContainer
import com.wingify.WingifyClient
import com.wingify.constants.Constants
import com.wingify.decorators.StorageDecorator
import com.wingify.enums.ApiEnum
import com.wingify.models.Feature
import com.wingify.models.Settings
import com.wingify.models.Storage
import com.vwo.models.user.FMEConfig
import com.wingify.models.user.WingifyUserContext
import com.vwo.packages.logger.enums.LogLevelEnum
import com.wingify.packages.segmentation_evaluator.enums.SegmentOperatorValueEnum
import com.wingify.packages.segmentation_evaluator.utils.SegmentUtil
import com.wingify.providers.StorageProvider
import com.wingify.services.LoggerService
import com.wingify.services.StorageService
import com.wingify.utils.DeviceInfo
import com.wingify.utils.CustomAttributeUtil
import com.wingify.utils.deviceTypeLookupError
import com.wingify.utils.JsonNode
import com.wingify.utils.asText
import com.wingify.utils.fieldNames
import com.wingify.utils.get
import com.wingify.utils.isArray
import com.wingify.utils.isTextual
import com.wingify.utils.iterator
import com.wingify.utils.size

/**
 * Evaluates user segments for feature targeting.
 *
 * This class is responsible for determining if a user qualifies for a specific feature based on
 * defined segment criteria and user attributes.
 */
class SegmentEvaluator(val serviceContainer: ServiceContainer) {
    var context: WingifyUserContext? = null
    var settings: Settings? = null
    var feature: Feature? = null

    private val surveyEventOperandEvaluator by lazy {
        SurveyEventOperandEvaluator(serviceContainer)
    }

    /**
     * Allow-listed custom attributes for the current evaluation.
     *
     * Populated by [prepareResolvedCustomAttributes] so `custom_attribute` operands
     * reuse one bag (and one warn log) per getFlag call.
     */
    var resolvedCustomAttributesBag: Map<String, Any> = emptyMap()
        private set

    /**
     * Resolves and caches custom attributes for the current [context] and [settings].
     *
     * Call once per getFlag evaluation to avoid repeating allow-list work and warn logs.
     */
    fun prepareResolvedCustomAttributes() {
        resolvedCustomAttributesBag = CustomAttributeUtil.resolvedCustomAttributes(
            context,
            settings,
            serviceContainer
        )
    }

    /**
     * Validates if the segmentation defined in the DSL is applicable based on the provided properties.
     *
     * A leaf may contain both `custom_variable` and `custom_attribute`. Each is evaluated
     * against its own property bag (`customVariables` vs [resolvedCustomAttributesBag]);
     * both must pass (AND).
     *
     * @param dsl The domain-specific language defining the segmentation rules.
     * @param properties Custom variables (and other context properties) for `custom_variable` operands.
     * @return `true` if the segmentation matches, `false` otherwise.
     */
    fun isSegmentationValid(dsl: JsonNode, properties: Map<String, Any>): Boolean {
        // Bare survey leaves ({ "vwo_surveyDisplayed": true }, { "252_vwo_survey…": … })
        // are not SegmentOperatorValueEnum values — route via adapter before fromValue.
        SurveySegmentDslAdapter.normalizeToSurveyOperand(dsl)?.let { surveyOperand ->
            return surveyEventOperandEvaluator.evaluate(surveyOperand, properties, context)
                ?: false
        }

        val customVariableKey = SegmentOperatorValueEnum.CUSTOM_VARIABLE.value
        val customAttributeKey = SegmentOperatorValueEnum.CUSTOM_ATTRIBUTE.value
        val customVariableNode = dsl.get(customVariableKey)
        val customAttributeNode = dsl.get(customAttributeKey)

        if (customVariableNode != null && customAttributeNode != null) {
            return evaluateCustomVariableWithSurvey(customVariableNode, properties) &&
                evaluateCustomVariableOperand(customAttributeNode, resolvedCustomAttributesBag)
        }

        if (customAttributeNode != null) {
            return evaluateCustomVariableOperand(customAttributeNode, resolvedCustomAttributesBag)
        }

        val entry: Map.Entry<String, JsonNode> = SegmentUtil.getKeyValue(dsl)
        val operator = entry.key
        val subDsl: JsonNode = entry.value

        // Evaluate based on the type of segmentation operator
        val operatorEnum: SegmentOperatorValueEnum =
            SegmentOperatorValueEnum.fromValueOrNull(operator) ?: return false

        when (operatorEnum) {
            SegmentOperatorValueEnum.NOT -> {
                val result = isSegmentationValid(subDsl, properties)
                return !result
            }

            SegmentOperatorValueEnum.AND -> return every(subDsl, properties)
            SegmentOperatorValueEnum.OR -> return some(subDsl, properties)

            SegmentOperatorValueEnum.CUSTOM_VARIABLE ->
                return evaluateCustomVariableWithSurvey(subDsl, properties)
            SegmentOperatorValueEnum.CUSTOM_ATTRIBUTE ->
                return evaluateCustomVariableOperand(subDsl, resolvedCustomAttributesBag)

            SegmentOperatorValueEnum.USER -> return SegmentOperandEvaluator(serviceContainer).evaluateUserDSL(
                subDsl.toString(),
                properties,
                settings?.accountId,
                feature,
                context
            )

            SegmentOperatorValueEnum.UA -> return SegmentOperandEvaluator(serviceContainer).evaluateUserAgentDSL(
                subDsl.asText(),
                context
            )

            SegmentOperatorValueEnum.DEVICE_TYPE -> {
                val appContext = StorageProvider.contextRef.get()
                deviceTypeLookupError(appContext)?.let { key ->
                    serviceContainer.getLoggerService()?.log(LogLevelEnum.ERROR, key, null)
                    return false
                }
                return SegmentOperandEvaluator(serviceContainer).evaluateStringOperandDSL(
                    subDsl.asText(),
                    DeviceInfo().getDeviceType(requireNotNull(appContext))
                )
            }

            SegmentOperatorValueEnum.DEVICE_MODEL -> return SegmentOperandEvaluator(serviceContainer).evaluateStringOperandDSL(
                subDsl.asText(),
                DeviceInfo().getDeviceModel()
            )

            SegmentOperatorValueEnum.LOCALE -> return SegmentOperandEvaluator(serviceContainer).evaluateStringOperandDSL(
                subDsl.asText(),
                DeviceInfo().getLocale()
            )

            SegmentOperatorValueEnum.OPERATING_SYSTEM -> return SegmentOperandEvaluator(serviceContainer).evaluateStringOperandDSL(
                subDsl.asText(),
                Constants.PLATFORM
            )

            SegmentOperatorValueEnum.OS_VERSION -> return SegmentOperandEvaluator(serviceContainer).evaluateStringOperandDSL(
                subDsl.asText(),
                DeviceInfo().getOsVersion()
            )

            SegmentOperatorValueEnum.APP_VERSION -> {
                val context = StorageProvider.contextRef.get() ?: return false

                return SegmentOperandEvaluator(serviceContainer).evaluateStringOperandDSL(
                    subDsl.asText(),
                    DeviceInfo().getApplicationVersion(context)
                )
            }

            SegmentOperatorValueEnum.MANUFACTURER -> return SegmentOperandEvaluator(serviceContainer).evaluateStringOperandDSL(
                subDsl.asText(),
                DeviceInfo().getManufacturer()
            )

            else -> return false
        }
    }

    /**
     * Evaluates a `custom_variable` operand, including Pulse survey keys.
     *
     * Survey operands return a boolean; other keys fall through to [evaluateCustomVariableOperand].
     */
    private fun evaluateCustomVariableWithSurvey(
        subDsl: JsonNode,
        properties: Map<String, Any>
    ): Boolean {
        surveyEventOperandEvaluator
            .evaluate(subDsl, properties, context)
            ?.let { return it }
        return evaluateCustomVariableOperand(subDsl, properties)
    }

    /**
     * Evaluates a `custom_variable` or `custom_attribute` operand against [properties].
     *
     * Both operators share the same operand DSL (equality, `gt`/`lt`, `wildcard`, `regex`, `inlist`).
     *
     * @param subDsl Operand node (key to operator/value map).
     * @param properties Custom variables, or the resolved custom-attribute bag.
     * @return `true` when the operand matches [properties].
     */
    private fun evaluateCustomVariableOperand(
        subDsl: JsonNode,
        properties: Map<String, Any>
    ): Boolean {
        return SegmentOperandEvaluator(serviceContainer).evaluateCustomVariableDSL(
            subDsl,
            properties,
            settings?.accountId,
            feature,
            context
        )
    }

    /**
     * Evaluates if any of the DSL nodes are valid using the OR logic.
     * @param dslNodes Array of DSL nodes to evaluate.
     * @param customVariables Custom variables provided for evaluation.
     * @return A boolean indicating if any of the nodes are valid.
     */
    fun some(dslNodes: JsonNode, customVariables: Map<String, Any>): Boolean {
        val uaParserMap: MutableMap<String, MutableList<String>> = mutableMapOf()

        for (dsl in dslNodes) {
            val fieldNames: Iterator<String> = dsl.fieldNames()
            while (fieldNames.hasNext()) {
                val key = fieldNames.next()
                // Check for leftover user-agent keys (null-safe: bare survey keys are not enum values).
                // os and device_type are evaluated locally in isSegmentationValid.
                val keyEnum: SegmentOperatorValueEnum? =
                    SegmentOperatorValueEnum.fromValueOrNull(key)
                if (keyEnum == SegmentOperatorValueEnum.BROWSER_AGENT || keyEnum == SegmentOperatorValueEnum.DEVICE) {
                    val value: JsonNode? = dsl.get(key)

                    if (!uaParserMap.containsKey(key)) {
                        uaParserMap[key] = ArrayList()
                    }

                    // Ensure value is treated as an array of strings
                    value?.let {
                        if (it.isArray) {
                            for (`val` in it) {
                                if (`val`.isTextual) {
                                    uaParserMap[key]!!.add(`val`.asText())
                                }
                            }
                        } else if (it.isTextual) {
                            uaParserMap[key]!!.add(it.asText())
                        }
                    }
                }

                // Check for feature toggle based on feature ID
                if (keyEnum == SegmentOperatorValueEnum.FEATURE_ID) {
                    val featureIdObject: JsonNode? = dsl.get(key)
                    val featureIdKeys: Iterator<String> =
                        featureIdObject?.fieldNames() ?: emptyList<String>().iterator()
                    if (featureIdKeys.hasNext()) {
                        val featureIdKey = featureIdKeys.next()
                        val featureIdValue: String =
                            featureIdObject?.get(featureIdKey)?.asText() ?: ""

                        if (featureIdValue == "on" || featureIdValue == "off") {
                            val features: List<Feature?>? = settings?.features
                            val feature = features?.firstOrNull { it?.id == featureIdKey.toInt() }

                            if (feature != null) {
                                val featureKey = feature.key
                                val result = context?.let {
                                    if (featureKey != null) {
                                        checkInUserStorage(featureKey, it)
                                    } else false
                                } ?: false
                                if (featureIdValue == "off") {
                                    return !result
                                }
                                return result
                            } else {
                                LoggerService.errorLog(
                                    key = "FEATURE_NOT_FOUND_WITH_ID",
                                    data = mapOf("featureIdKey" to featureIdKey),
                                    debugData = mapOf(
                                        "an" to ApiEnum.GET_FLAG.value,
                                        "uuid" to (context?.getUuid(serviceContainer) ?: ""),
                                        "sId" to (context?.sessionId
                                            ?: FMEConfig.generateSessionId())
                                    ),
                                    shouldSendToVWO = true,
                                    serviceContainer = serviceContainer
                                )
                                return false // Handle the case when feature is not found
                            }
                        }
                    }
                }
            }

            // Recursively check each DSL node (local os/device_type, custom vars, …)
            if (isSegmentationValid(dsl, customVariables)) {
                return true
            }
        }

        return evaluateUaParserMap(uaParserMap)
    }

    /**
     * Evaluates leftover browser_string/device keys after local OR operands miss.
     *
     * Returns false when [uaParserMap] is empty. Validation errors are logged and treated as a miss.
     *
     * @param uaParserMap Map of expected user agent values collected from the OR nodes.
     * @return A boolean indicating if the leftover user agent criteria match.
     */
    internal fun evaluateUaParserMap(uaParserMap: Map<String, MutableList<String>>): Boolean {
        if (uaParserMap.isEmpty()) return false
        return try {
            checkUserAgentParser(uaParserMap)
        } catch (err: Exception) {
            LoggerService.errorLog(
                key = "USER_AGENT_VALIDATION_ERROR",
                data = mapOf(Constants.ERR to err),
                debugData = mapOf(
                    "an" to ApiEnum.GET_FLAG.value,
                    "uuid" to (context?.getUuid(serviceContainer) ?: ""),
                    "sId" to (context?.sessionId ?: 0)
                ),
                shouldSendToVWO = true,
                serviceContainer = serviceContainer
            )
            false
        }
    }

    /**
     * Evaluates all DSL nodes using the AND logic.
     * @param dslNodes Array of DSL nodes to evaluate.
     * @param customVariables Custom variables provided for evaluation.
     * @return A boolean indicating if all nodes are valid.
     */
    fun every(dslNodes: JsonNode, customVariables: Map<String, Any>): Boolean {
        val locationMap: MutableMap<String, Any> = mutableMapOf()
        for (dsl in dslNodes) {
            val fieldNames: Iterator<String> = dsl.fieldNames()
            while (fieldNames.hasNext()) {
                val key = fieldNames.next()
                // Check if the DSL node contains location-related keys (null-safe for survey leaves)
                val keyEnum: SegmentOperatorValueEnum? =
                    SegmentOperatorValueEnum.fromValueOrNull(key)
                if (keyEnum == SegmentOperatorValueEnum.COUNTRY || keyEnum == SegmentOperatorValueEnum.REGION || keyEnum == SegmentOperatorValueEnum.CITY) {
                    addLocationValuesToMap(dsl, locationMap)
                    // Check if the number of location keys matches the number of DSL nodes
                    if (locationMap.size == dslNodes.size()) {
                        return checkLocationPreSegmentation(locationMap)
                    }
                    continue
                }
                val res = isSegmentationValid(dsl, customVariables)
                if (!res) {
                    return false
                }
            }
        }
        return true
    }

    /**
     * Adds location values from a DSL node to a map.
     * @param dsl DSL node containing location data.
     * @param locationMap Map to store location data.
     */
    fun addLocationValuesToMap(dsl: JsonNode, locationMap: MutableMap<String, Any>) {
        // Add country, region, and city information to the location map if present
        val keyEnum: SegmentOperatorValueEnum =
            SegmentOperatorValueEnum.fromValueOrNull(dsl.fieldNames().next()) ?: return
        if (keyEnum == SegmentOperatorValueEnum.COUNTRY) {
            dsl.get(keyEnum.value)?.asText()?.let { locationMap[keyEnum.value] = it }
        }
        if (keyEnum == SegmentOperatorValueEnum.REGION) {
            dsl.get(keyEnum.value)?.asText()?.let { locationMap[keyEnum.value] = it }
        }
        if (keyEnum == SegmentOperatorValueEnum.CITY) {
            dsl.get(keyEnum.value)?.asText()?.let { locationMap[keyEnum.value] = it }
        }
    }

    /**
     * Checks if the user's location matches the expected location criteria.
     * @param locationMap Map of expected location values.
     * @return A boolean indicating if the location matches.
     */
    fun checkLocationPreSegmentation(locationMap: Map<String, Any>): Boolean {
        // Check if location data is available and matches the expected values
        val location = context?.vwo?.location
        if (location.isNullOrEmpty()) {
            return false
        }
        return SegmentUtil.valuesMatch(locationMap, location)
    }

    /**
     * Checks if the user's device information matches the expected criteria.
     * @param uaParserMap Map of expected user agent values.
     * @return A boolean indicating if the user agent matches.
     */
    fun checkUserAgentParser(uaParserMap: Map<String, MutableList<String>>): Boolean {
        // Ensure user's user agent is available
        val userAgent = StorageProvider.userAgent
        if (userAgent.isEmpty()) {
            LoggerService.errorLog(
                key = "USER_AGENT_PRE_SEGMENT_ERROR",
                data = emptyMap(),
                debugData = mapOf(
                    "an" to ApiEnum.GET_FLAG.value,
                    "uuid" to (context?.getUuid(serviceContainer) ?: ""),
                    "sId" to (context?.sessionId ?: 0)
                ),
                shouldSendToVWO = true,
                serviceContainer = serviceContainer
            )
            return false
        }
        // Check if user agent data is available and matches the expected values
        val userAgentContext = context?.vwo?.userAgent
        if (userAgentContext.isNullOrEmpty()) {
            return false
        }

        return SegmentUtil.checkValuePresent(uaParserMap, userAgentContext)
    }

    /**
     * Checks if the feature is enabled for the user by querying the storage.
     * @param settings The settings model containing configuration.
     * @param featureKey The key of the feature to check.
     * @param context The context object to check against.
     * @return A boolean indicating if the feature is enabled for the user.
     */
    fun checkInUserStorage(
        featureKey: String,
        context: WingifyUserContext
    ): Boolean {
        val storageService = StorageService(serviceContainer)
        val storedDataMap: Map<String, Any>? =
            StorageDecorator().getFeatureFromStorage(featureKey, context, storageService)
        try {
            val storageMapAsString: String =
                WingifyClient.objectMapper.writeValueAsString(
                    storedDataMap ?: emptyMap<String, Any>()
                )
            val storedData: Storage? =
                WingifyClient.objectMapper.readValue(storageMapAsString, Storage::class.java)

            if (storedData != null && storedData.isDecisionExpired()) {
                return false
            }

            return storedData != null && (storedDataMap?.size ?: 0) > 1
        } catch (exception: Exception) {
            serviceContainer.getLoggerService()?.log(
                LogLevelEnum.ERROR,
                "Error in checking feature in user storage. Got error: $exception"
            )
            return false
        }
    }
}
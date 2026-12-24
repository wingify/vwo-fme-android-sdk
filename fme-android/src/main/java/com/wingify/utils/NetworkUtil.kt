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

import com.wingify.ServiceContainer
import com.wingify.WingifyClient
import com.wingify.constants.Constants
import com.wingify.constants.Constants.IMPRESSION_NO_FEATURE_ID
import com.wingify.constants.Constants.PRODUCT_NAME
import com.wingify.constants.Constants.VWO_FS_ENVIRONMENT
import com.wingify.enums.EventEnum
import com.wingify.interfaces.networking.HttpMethods
import com.wingify.enums.HeadersEnum
import com.wingify.enums.UrlEnum
import com.wingify.models.Settings
import com.wingify.models.request.Event
import com.wingify.models.request.EventArchData
import com.wingify.models.request.EventArchPayload
import com.wingify.models.request.EventArchQueryParams.RequestQueryParams
import com.wingify.models.request.EventArchQueryParams.SettingsQueryParams
import com.wingify.models.request.Props
import com.wingify.models.request.visitor.Visitor
import com.vwo.models.user.FMEConfig
import com.wingify.models.user.WingifyUserContext
import com.vwo.packages.logger.enums.LogLevelEnum
import com.wingify.packages.network_layer.manager.NetworkManager
import com.wingify.packages.network_layer.models.RequestModel
import com.wingify.providers.StorageProvider
import com.wingify.services.LoggerService
import com.wingify.services.PeriodicDataUploader
import java.util.Calendar
import kotlin.collections.set

/**
 * Provides network-related utility functions.
 *
 * This class offers helper methods for performing network operations, such as making API requests,
 * handling network responses, and managing network connectivity.
 */
class NetworkUtil {
    /**
     * Creates the query parameters for the settings API.
     * @param apikey  The sdk key of the account.
     * @param accountId The ID of the account.
     * @return
     */
    fun getSettingsPath(apikey: String?, accountId: Int): MutableMap<String, String> {
        val settingsQueryParams =
            SettingsQueryParams(apikey!!, generateRandom(), accountId.toString())

        return settingsQueryParams.getQueryParams()
    }

    companion object {
        /**
         * Creates the base properties for the event arch APIs.
         * @param setting  The settings model containing configuration.
         * @param eventName  The name of the event.
         * @param visitorUserAgent  The user agent of the user.
         * @param ipAddress  The IP address of the user.
         * @return
         */
        fun getEventsBaseProperties(
            eventName: String,
            visitorUserAgent: String?,
            ipAddress: String?,
            serviceContainer: ServiceContainer,
            isUsageStatsEvent: Boolean = false,
            usageStatsAccountId: Int = 0,
        ): MutableMap<String, String> {

            val requestQueryParams = RequestQueryParams(
                eventName,
                serviceContainer.getAccountId().toString(),
                serviceContainer.getSdkKey(),
                visitorUserAgent,
                ipAddress,
                generateEventUrl(serviceContainer)
            )
            if (isUsageStatsEvent) {
                requestQueryParams.a = usageStatsAccountId.toString()
            } else {
                requestQueryParams.env = serviceContainer.getSettingsManager()?.sdkKey
            }

            requestQueryParams.queryParams["sn"] = SDKMetaUtil.sdkName
            requestQueryParams.queryParams["sv"] = SDKMetaUtil.sdkVersion
            requestQueryParams.queryParams["pt"] = Constants.PLATFORM
            return requestQueryParams.queryParams
        }

        /**
         * Creates the base payload for the event arch APIs.
         * @param settings The settings model containing configuration.
         * @param userId  The ID of the user.
         * @param eventName The name of the event.
         * @param visitorUserAgent The user agent of the user.
         * @param ipAddress The IP address of the user.
         * @return
         */
        fun getEventBasePayload(
            settings: Settings?,
            context: WingifyUserContext?,
            userId: String?,
            eventName: String,
            visitorUserAgent: String?,
            ipAddress: String?,
            serviceContainer: ServiceContainer,
            isUsageStatsEvent: Boolean = false,
            usageStatsAccountId: Int = 0,
            shouldGenerateUUID: Boolean = true,
        ): EventArchPayload {

            val accountId = if (isUsageStatsEvent) {
                usageStatsAccountId
            } else {
                serviceContainer.getAccountId()
            }

            val uuid = if (shouldGenerateUUID) {
                UUIDUtils.getUUID(userId, accountId.toString())
            } else {
                userId.toString()
            }
            val eventArchData = EventArchData()
            eventArchData.msgId = generateMsgId(uuid)
            eventArchData.visId = uuid
            eventArchData.sessionId = context?.sessionId
            setOptionalVisitorData(eventArchData, visitorUserAgent, ipAddress)

            val event = createEvent(eventName, isUsageStatsEvent, serviceContainer)
            eventArchData.event = event
            val visitor = if (isUsageStatsEvent) {
                null
            } else {
                createVisitor(isUsageStatsEvent, serviceContainer)
            }
            eventArchData.visitor = visitor

            val eventArchPayload = EventArchPayload()
            eventArchPayload.d = eventArchData
            return eventArchPayload
        }

        /**
         * Sets the optional visitor data for the event arch APIs.
         * @param eventArchData The event model containing the event data.
         * @param visitorUserAgent The user agent of the user.
         * @param ipAddress The IP address of the user.
         */
        private fun setOptionalVisitorData(
            eventArchData: EventArchData,
            visitorUserAgent: String?,
            ipAddress: String?
        ) {
            if (!visitorUserAgent.isNullOrEmpty()) {
                eventArchData.visitor_ua = visitorUserAgent
            }

            if (!ipAddress.isNullOrEmpty()) {
                eventArchData.visitor_ip = ipAddress
            }
        }

        /**
         * Creates the event model for the event arch APIs.
         * @param eventName The name of the event.
         * @param settings The settings model containing configuration.
         * @return The event model.
         */
        private fun createEvent(
            eventName: String,
            isUsageStatsEvent: Boolean = false,
            serviceContainer: ServiceContainer
        ): Event {
            val event = Event()
            val props = createProps(isUsageStatsEvent, serviceContainer)
            event.props = props
            event.name = eventName
            event.time = System.currentTimeMillis()
            return event
        }

        /**
         * Creates the visitor model for the event arch APIs.
         * @param settings The settings model containing configuration.
         * @return The visitor model.
         */
        private fun createProps(
            isUsageStatsEvent: Boolean = false,
            serviceContainer: ServiceContainer
        ): Props {
            val props = Props()
            props.setSdkName(SDKMetaUtil.sdkName)
            props.setSdkVersion(SDKMetaUtil.sdkVersion)
            if (!isUsageStatsEvent) {
                props.setEnvKey(serviceContainer.getSdkKey())
            }
            return props
        }

        /**
         * Creates the visitor model for the event arch APIs.
         * @param settings The settings model containing configuration.
         * @return The visitor model.
         */
        private fun createVisitor(
            isUsageStatsEvent: Boolean = false,
            serviceContainer: ServiceContainer
        ): Visitor {
            val visitor = Visitor()
            val visitorProps: MutableMap<String, Any> = HashMap()
            if (!isUsageStatsEvent) {
                visitorProps[VWO_FS_ENVIRONMENT] = serviceContainer.getSdkKey()
            }
            visitor.setProps(visitorProps)
            return visitor
        }

        /**
         * Adds custom variables and custom attributes to visitor props for post-segmentation.
         *
         * Custom variables are included only when listed in [WingifyUserContext.postSegmentationVariables].
         * Validated custom attributes are always attached when a variation is shown.
         *
         * @param properties The payload data for the event.
         * @param context The user context containing customVariables, postSegmentationVariables,
         * and customAttributes.
         * @param settings Account settings used to validate custom attribute keys.
         * @param serviceContainer Logger container for invalid-key warnings.
         */
        private fun addCustomVariablesToVisitorProps(
            properties: EventArchPayload,
            context: WingifyUserContext?,
            settings: Settings,
            serviceContainer: ServiceContainer
        ) {
            // A temporary map to hold all custom variables and device info to be added.
            val variablesToAdd = mutableMapOf<String, Any>()

            // Check if the context has both post-segmentation keys and custom variables.
            if (context?.postSegmentationVariables != null && context.customVariables.isNotEmpty()) {
                // Iterate through the keys specified for post-segmentation.
                for (key in context.postSegmentationVariables!!) {
                    // If a post-segmentation key exists in the custom variables map,
                    // add it to our temporary map.
                    if (context.customVariables.containsKey(key)) {
                        variablesToAdd[key] = context.customVariables[key]!!
                    }
                }
            }

            // Custom attributes that passed settings validation are always sent for post-segmentation
            // when a variation is shown (pre-seg already succeeded for this impression path).
            variablesToAdd.putAll(
                CustomAttributeUtil.resolvedCustomAttributes(context, settings, serviceContainer)
            )

            // Get the Android application context from the singleton StorageProvider.
            // Use .let to safely execute the block only if the context reference is not null.
            StorageProvider.contextRef.get()?.let {
                // Retrieve all device details using the application context.
                val deviceInfo = DeviceInfo().getAllDeviceDetails(it)
                // Add all gathered device info to our temporary map.
                variablesToAdd.putAll(deviceInfo)
            }

            // Check if there are any variables to add to prevent unnecessary operations.
            if (variablesToAdd.isNotEmpty()) {
                val existingProps = properties.d?.visitor?.props ?: mutableMapOf()

                // Merge the new variables (custom variables + device info) into the existing properties.
                existingProps.putAll(variablesToAdd)

                // Set the updated properties map back into the event payload's visitor object.
                properties.d?.visitor?.setProps(existingProps)
            }
        }

        /**
         * Returns the payload data for the track user API.
         *
         * For `vwo_variationShown`, also attaches post-segmentation custom variables
         * and allow-listed custom attributes to visitor props.
         *
         * @param settings The settings model containing configuration.
         * @param context The user context for this impression.
         * @param userId The ID of the user.
         * @param eventName The name of the event.
         * @param campaignId The ID of the campaign.
         * @param variationId The ID of the variation.
         * @param visitorUserAgent The user agent of the user.
         * @param ipAddress The IP address of the user.
         * @param featureId Optional feature id included on the event props.
         * @param serviceContainer SDK services used for payload construction and logging.
         * @return Serialized event-arch payload as a map.
         */
        fun getTrackUserPayloadData(
            settings: Settings,
            context: WingifyUserContext,
            userId: String?,
            eventName: String,
            campaignId: Int,
            variationId: Int,
            visitorUserAgent: String?,
            ipAddress: String?,
            featureId: Int?,
            serviceContainer: ServiceContainer
        ): Map<String, Any> {
            val properties = getEventBasePayload(
                settings,
                context,
                userId,
                eventName,
                visitorUserAgent,
                ipAddress,
                serviceContainer
            )
            properties.d!!.event!!.props!!.id = campaignId
            properties.d!!.event!!.props!!.variation = variationId.toString()
            properties.d!!.event!!.props!!.setFirst(1)

            if (featureId != null && featureId != IMPRESSION_NO_FEATURE_ID) {
                properties.d?.event?.props?.fId = featureId
                properties.d?.event?.props?.vwoFId = featureId
            }

            if (eventName == EventEnum.VWO_VARIATION_SHOWN.value) {
                properties.d?.event?.props?.setIsMII(FMEConfig.isMISdkLinked)
                addCustomVariablesToVisitorProps(properties, context, settings, serviceContainer)
            }

            LoggerService.debugLog(
                key = "IMPRESSION_FOR_TRACK_USER",
                data = mapOf(
                    "accountId" to settings.accountId.toString(),
                    "userId" to (userId ?: ""),
                    "campaignId" to campaignId.toString()
                ),
                context = context,
                serviceContainer = serviceContainer
            )
            val payload: Map<*, *> =
                WingifyClient.objectMapper.convertValue(properties, MutableMap::class.java)
            return removeNullValues(payload)
        }

        /**
         * Returns the payload data for the goal API.
         * @param settings  The settings model containing configuration.
         * @param userId  The ID of the user.
         * @param eventName  The name of the event.
         * @param context  The user context model containing user-specific data.
         * @param eventProperties event properties for the event
         * @return  Map containing the payload data.
         */
        fun getTrackGoalPayloadData(
            settings: Settings,
            userId: String?,
            eventName: String,
            context: WingifyUserContext,
            eventProperties: Map<String, Any>,
            serviceContainer: ServiceContainer
        ): Map<String, Any?> {
            val properties = getEventBasePayload(
                settings,
                context,
                userId,
                eventName,
                StorageProvider.userAgent,
                StorageProvider.ipAddress,
                serviceContainer
            )
            properties.d?.event?.props?.setCustomEvent(true)
            addCustomEventProperties(properties, eventProperties)
            LoggerService.debugLog(
                key = "IMPRESSION_FOR_TRACK_GOAL",
                data = mapOf(
                    "eventName" to eventName,
                    "accountId" to settings.accountId.toString(),
                    "userId" to (userId ?: "")
                ),
                context = context,
                serviceContainer = serviceContainer
            )
            val payload: Map<*, *> =
                WingifyClient.objectMapper.convertValue(properties, MutableMap::class.java)
            return removeNullValues(payload)
        }

        /**
         * Adds custom event properties to the payload.
         * @param properties The payload data for the event.
         * @param eventProperties The custom event properties to add.
         */
        private fun addCustomEventProperties(
            properties: EventArchPayload,
            eventProperties: Map<String, Any>?
        ) {
            if (eventProperties != null) {
                properties.d?.event?.props?.setAdditionalProperties(eventProperties)
            }
        }

        /**
         * Returns the payload data for the attribute API.
         * @param settings  The settings model containing configuration.
         * @param userId  The ID of the user.
         * @param eventName The name of the event.
         * @param attributeMap - Map of attribute key and value to be set
         * @return
         */
        fun getAttributePayloadData(
            settings: Settings,
            context: WingifyUserContext,
            userId: String?,
            eventName: String,
            attributeMap: Map<String, Any>,
            serviceContainer: ServiceContainer
        ): Map<String, Any> {
            val properties = getEventBasePayload(
                settings,
                context,
                userId,
                eventName,
                null,
                null,
                serviceContainer
            )
            properties.d?.event?.props?.setCustomEvent(true)
            properties.d?.visitor?.props?.putAll(attributeMap)
            LoggerService.debugLog(
                key = "IMPRESSION_FOR_SYNC_VISITOR_PROP",
                data = mapOf(
                    "eventName" to eventName,
                    "accountId" to settings.accountId.toString(),
                    "userId" to (userId ?: "")
                ),
                context = context,
                serviceContainer = serviceContainer
            )
            val payload: Map<*, *> =
                WingifyClient.objectMapper.convertValue(properties, MutableMap::class.java)
            return removeNullValues(payload)
        }

        /**
         * Returns the payload data for the user tracking evaluation event
         * ([EventEnum.VWO_FE_TRACK_USAGE]).
         *
         * @param settings Account settings used for account id and logging.
         * @param context User context for the evaluation.
         * @param userId Effective user id to attach to the event.
         * @param featureKey Feature key being evaluated.
         * @param featureId Feature id when known; omitted from props when null.
         * @param serviceContainer SDK service container for payload construction and logging.
         * @return Non-null payload map ready to POST.
         */
        fun getUserTrackingPayloadData(
            settings: Settings,
            context: WingifyUserContext,
            userId: String?,
            featureKey: String,
            featureId: Int?,
            serviceContainer: ServiceContainer,
        ): Map<String, Any> {
            val properties = getEventBasePayload(
                settings,
                context,
                userId,
                EventEnum.VWO_FE_TRACK_USAGE.value,
                StorageProvider.userAgent,
                StorageProvider.ipAddress,
                serviceContainer,
            )
            properties.d?.event?.props?.setData(mapOf("featureKey" to featureKey))
            if (featureId != null) {
                properties.d?.event?.props?.fId = featureId
            }
            LoggerService.debugLog(
                key = "IMPRESSION_FOR_USER_TRACKED",
                data = mapOf(
                    "accountId" to settings.accountId.toString(),
                    "userId" to (userId ?: ""),
                    "featureKey" to featureKey
                ),
                context = context,
                serviceContainer = serviceContainer
            )
            val payload: Map<*, *> =
                WingifyClient.objectMapper.convertValue(properties, MutableMap::class.java)
            return removeNullValues(payload)
        }

        /**
         * Returns the payload data for the messaging event.
         * @param messageType The type of the message.
         * @param message The content of the message.
         * @param eventName The name of the event.
         * @return
         */
        fun getMessagingEventPayload(
            messageType: String,
            message: String,
            eventName: String,
            serviceContainer: ServiceContainer
        ): Map<String, Any> {
            val userId =
                serviceContainer.getAccountId().toString() + "_" + serviceContainer.getSdkKey()
            val properties =
                getEventBasePayload(null, null, userId, eventName, null, null, serviceContainer)
            properties.d?.event?.props?.setProduct(PRODUCT_NAME)
            val data: MutableMap<String, Any> = HashMap()
            data["type"] = messageType

            val messageContent: MutableMap<String, Any> = HashMap()
            messageContent["title"] = message
            messageContent["dateTime"] = System.currentTimeMillis()

            data["content"] = messageContent
            properties.d!!.event!!.props!!.setData(data)

            val payload: Map<*, *> = WingifyClient.objectMapper.convertValue(
                properties,
                MutableMap::class.java
            )
            return removeNullValues(payload)
        }

        /**
         * Builds an initConfig map from the init options stored in the service container.
         * Keys match the Node SDK init event so the dashboard can read them the same way.
         *
         * @param serviceContainer Container holding [WingifyInitOptions], or null.
         * @return Init-config map, or null when [serviceContainer] or its options are missing.
         */
        private fun buildInitConfig(serviceContainer: ServiceContainer?): Map<String, Any>? {
            val options = serviceContainer?.getInitOptions() ?: return null
            return InitConfig.from(options)
        }

        /**
         * Returns the payload data for the SDK init event.
         *
         * @param eventName The name of the event (typically [EventEnum.VWO_INIT_CALLED]).
         * @param serviceContainer SDK service container for account id, sdk key, and payload helpers.
         * @return Payload map, or empty when account id or sdk key is missing.
         */
        fun getSDKInitEventPayload(
            eventName: String,
            serviceContainer: ServiceContainer
        ): Map<String, Any> {
            val settingsManager = serviceContainer.getSettingsManager()
            val accountId = settingsManager?.accountId
            val sdkKey = settingsManager?.sdkKey
            if (accountId == null || sdkKey == null)
                return emptyMap()

            val uniqueKey = accountId.toString() + "_" + sdkKey
            val properties =
                getEventBasePayload(null, null, uniqueKey, eventName, null, null, serviceContainer)

            // Set the required fields as specified
            properties.d?.event?.props?.let { props ->

                val map = mapOf(VWO_FS_ENVIRONMENT to sdkKey)
                props.setAdditionalProperties(map)
                props.setProduct(PRODUCT_NAME)

                props.setData(mapOf("isSDKInitialized" to true))
            }

            val payload: Map<*, *> = WingifyClient.objectMapper.convertValue(
                properties,
                MutableMap::class.java
            )
            return removeNullValues(payload)
        }

        /**
         * Parses a collect/batch API response body for DaCDN panic-mode and force-refresh
         * control signals and applies them to [serviceContainer]'s [PanicManager].
         * A force-refresh is triggered at most once at a time (guarded by [PanicManager.tryStartRefresh]).
         *
         * @param responseData Raw collect or batch response body, or null.
         * @param serviceContainer Container whose [PanicManager] should receive the control signals.
         * @param statusCode HTTP status; non-2xx responses are ignored. Null skips the status check.
         */
        fun applyDaCdnControlFromNetworkResponse(
            responseData: String?,
            serviceContainer: ServiceContainer,
            statusCode: Int? = null,
        ) {
            if (statusCode != null && (statusCode < 200 || statusCode >= 300)) return
            val result = serviceContainer.panicManager.applyResponseControl(responseData.orEmpty())
            if (result.shouldTriggerForceRefresh) {
                serviceContainer.triggerForceRefresh(result.isRefreshFromPanicClear)
            }
        }

        /**
         * Fires a minimal collect event ([EventEnum.VWO_COLLECT_CONTROL_PING]).
         * When [launchAsync] is true (API-block path), work runs on a background coroutine.
         * Confirmation pings pass false and run on the caller's coroutine so the ping mutex can wrap completion.
         *
         * @param context User context used as the heartbeat visitor id.
         * @param serviceContainer SDK service container for network, logging, and panic state.
         * @param launchAsync true to run on a background coroutine; false to run synchronously.
         */
        fun sendPanicHeartbeat(
            context: WingifyUserContext,
            serviceContainer: ServiceContainer,
            launchAsync: Boolean = true,
        ) {
            val work = {
                try {
                    NetworkManager.attachClient()
                    val eventName = EventEnum.VWO_COLLECT_CONTROL_PING.value
                    val properties =
                        getEventsBaseProperties(eventName, null, null, serviceContainer)
                    val payload = getEventBasePayload(
                        serviceContainer.getSettings(), context, context.id,
                        eventName, null, null, serviceContainer
                    )
                    val payloadMap =
                        WingifyClient.objectMapper.convertValue(payload, MutableMap::class.java)
                    val request = RequestModel(
                        serviceContainer.getBaseUrl(), "POST", UrlEnum.EVENTS.url,
                        properties, removeNullValues(payloadMap), createHeaders(null, null),
                        serviceContainer.getSettingsManager()?.protocol,
                        serviceContainer.getSettingsManager()?.port ?: 0
                    )
                    request.eventName = eventName
                    LoggerService.debugLog(
                        key = "PANIC_HEARTBEAT_SENT",
                        data = mapOf("userId" to (context.id ?: "")),
                        context = context,
                        serviceContainer = serviceContainer
                    )
                    val response = NetworkManager.post(request, serviceContainer)
                    if (response != null && response.statusCode == 200) {
                        LoggerService.debugLog(
                            key = "PANIC_HEARTBEAT_RESPONSE_RECEIVED",
                            context = context,
                            serviceContainer = serviceContainer
                        )
                    } else {
                        serviceContainer.getLoggerService()?.log(
                            LogLevelEnum.WARN, "PANIC_HEARTBEAT_FAILED",
                            mapOf(
                                "statusCode" to (response?.statusCode?.toString() ?: "no_response")
                            )
                        )
                    }
                } catch (_: Exception) {
                    serviceContainer.getLoggerService()
                        ?.log(LogLevelEnum.ERROR, "FAILURE_PANIC_HEARTBEAT", mapOf())
                }
            }
            if (launchAsync) serviceContainer.executeOnCoroutine { work() } else work()
        }

        /**
         * Sends a POST request to the VWO server.
         *
         * @param properties The properties required for the request.
         * @param payload The payload data for the request.
         * @param userAgent The user agent of the user.
         * @param ipAddress The IP address of the user.
         * @param serviceContainer SDK service container for host, batching, and logging.
         * @param campaignInfo Optional campaign metadata attached to the request.
         */
        fun sendPostApiRequest(
            properties: MutableMap<String, String>,
            payload: Map<String, Any?>?,
            userAgent: String?,
            ipAddress: String?,
            serviceContainer: ServiceContainer,
            campaignInfo: Map<String, Any> = emptyMap(),
        ) {
            try {
                NetworkManager.attachClient()
                val headers = createHeaders(userAgent, ipAddress)
                val request = RequestModel(
                    serviceContainer.resolveHost(HttpMethods.POST),
                    HttpMethods.POST.value,
                    UrlEnum.EVENTS.url,
                    properties,
                    payload,
                    headers,
                    serviceContainer.resolveScheme(),
                    serviceContainer.getSettingsManager()?.port ?: 0,
                )
                request.eventName = properties["en"].orEmpty()
                request.campaignInfo = campaignInfo
                NetworkManager.postAsync(request, serviceContainer)
                if (serviceContainer.usageStats.getStats().isNotEmpty())
                    serviceContainer.usageStats.clearUsageStats()
            } catch (exception: Exception) {
                serviceContainer.getLoggerService()?.log(
                    LogLevelEnum.ERROR,
                    "NETWORK_CALL_FAILED",
                    object : HashMap<String?, String?>() {
                        init {
                            put("method", HttpMethods.POST.value)
                            put("err", exception.toString())
                        }
                    })
            }
        }

        /**
         * POSTs immediately so DaCDN panic/forceRefresh on the response is applied this round-trip.
         *
         * @param queryParams Collect query string; `null` if none.
         * @param payload Event body; `null` if none.
         * @param serviceContainer Host, scheme, and panic handling.
         * @param eventName Event name stamped on the request.
         */
        fun sendGatewayEvent(
            queryParams: MutableMap<String, String>?,
            payload: Map<String, Any?>?,
            serviceContainer: ServiceContainer,
            eventName: String
        ) {
            try {
                NetworkManager.attachClient()
                val headers = createHeaders(null, null)
                val request = RequestModel(
                    url = serviceContainer.resolveHost(HttpMethods.POST),
                    method = HttpMethods.POST.value,
                    path = UrlEnum.EVENTS.url,
                    query = queryParams,
                    body = payload,
                    headers = headers,
                    scheme = serviceContainer.resolveScheme(),
                    port = serviceContainer.getSettingsManager()?.port ?: 0
                )
                request.eventName = eventName
                // Send immediately (do not enqueue in batch) so DaCDN panic/forceRefresh on the response is applied.
                postCollectImmediately(request, serviceContainer)
            } catch (_: Exception) {
                /*serviceContainer.getLoggerService()?.log(
                    LogLevelEnum.ERROR,
                    "NETWORK_CALL_FAILED",
                    object : HashMap<String?, String?>() {
                        init {
                            put("method", HttpMethods.POST.value)
                            put("err", exception.toString())
                        }
                    })*/
            }
        }

        /**
         * POSTs a messaging event through collect.
         *
         * @param properties Collect query string; `null` if none.
         * @param payload Event body; `null` if none.
         * @param serviceContainer Host, scheme, and panic handling.
         * @param eventName Event name stamped on the request.
         */
        fun sendMessagingEvent(
            properties: MutableMap<String, String>?,
            payload: Map<String, Any?>?,
            serviceContainer: ServiceContainer,
            eventName: String,
        ) {
            try {
                NetworkManager.attachClient()
                val headers = createHeaders(null, null)
                val request = RequestModel(
                    url = serviceContainer.resolveHost(HttpMethods.POST),
                    method = HttpMethods.POST.value,
                    path = UrlEnum.EVENTS.url,
                    query = properties,
                    body = payload,
                    headers = headers,
                    scheme = serviceContainer.resolveScheme(),
                    port = serviceContainer.getSettingsManager()?.port ?: 0
                )
                request.eventName = eventName
                // Same as sendGatewayEvent: init / usage-stats / debug responses may carry panicMode / forceRefresh.
                postCollectImmediately(request, serviceContainer)
            } catch (exception: Exception) {
                LoggerService.debugLog(
                    key = "NETWORK_CALL_FAILED",
                    data = mapOf(
                        "method" to HttpMethods.POST.value,
                        "err" to exception.toString()
                    ),
                    serviceContainer = serviceContainer
                )
            }
        }

        /**
         * POSTs collect events immediately so DaCDN control fields on the response are applied now.
         * Track/impression traffic still uses [NetworkManager.postAsync] (batching).
         * Failed requests fall back to the offline queue.
         *
         * @param request Collect request to POST.
         * @param serviceContainer SDK service container for network and offline fallback.
         */
        private fun postCollectImmediately(request: RequestModel, serviceContainer: ServiceContainer) {
            serviceContainer.executeOnCoroutine {
                val response = NetworkManager.post(request, serviceContainer)
                if (StorageProvider.sdkDataManager == null) return@executeOnCoroutine
                if (response == null || response.statusCode != 200) {
                    NetworkManager.addToBatch(request, serviceContainer)
                    StorageProvider.contextRef.get()?.let { PeriodicDataUploader().enqueue(it) }
                }
            }
        }

        /**
         * Constructs the payload for an SDK usage statistics event.
         *
         * This function generates a map representing the data payload that will be sent
         * to track SDK usage. It incorporates essential information such as the
         * event type, account identifiers, and collected usage statistics.
         *
         * @param event The type of SDK usage event being tracked.
         *              This is an enum value from `EventEnum`.
         * @param usageStatsAccountId The account ID specifically designated for tracking usage statistics.
         *                            This might be different from the main VWO account ID.
         * @param serviceContainer SDK service container for payload construction.
         * @param settingsFetchTime Time taken to fetch settings in milliseconds.
         * @param sdkInitTime Time taken to initialize the SDK in milliseconds.
         * @return A map containing the non-null key-value pairs representing the payload
         *         for the SDK usage statistics event. This map is ready to be serialized
         *         (e.g., to JSON) and sent to the server.
         */
        fun getSDKUsageStatsEventPayload(
            event: EventEnum,
            usageStatsAccountId: Int,
            serviceContainer: ServiceContainer,
            settingsFetchTime: Long? = null,
            sdkInitTime: Long? = null,
        ): Map<String, Any> {
            val settingsManager = serviceContainer.getSettingsManager()
            val accountId = settingsManager?.accountId
            val sdkKey = settingsManager?.sdkKey
            val userId = "${accountId}_$sdkKey"

            val properties = getEventBasePayload(
                null,
                null,
                userId,
                event.value,
                null,
                null,
                serviceContainer,
                true,
                usageStatsAccountId
            )

            // Set the required fields
            properties.d?.event?.props?.let { props ->
                props.setProduct(PRODUCT_NAME)

                val usageStats = serviceContainer.usageStats.getStats()
                if (usageStats.isNotEmpty()) {
                    props.setVwoMeta(usageStats)
                }
                val data = mutableMapOf<String, Any>()
                settingsFetchTime?.let { data["settingsFetchTime"] = it }
                sdkInitTime?.let { data["sdkInitTime"] = it }
                buildInitConfig(serviceContainer)?.let { data["initConfig"] = it }
                if (data.isNotEmpty()) {
                    props.setData(data)
                }
            }
            val payload: Map<*, *> = WingifyClient.objectMapper.convertValue(
                properties,
                MutableMap::class.java
            )
            return removeNullValues(payload)
        }

        /**
         * Removes null values from the map. If the value is a map, recursively removes null values from the nested map.
         * @param originalMap The map containing null/non-null values
         * @return  Map containing non-null values.
         */
        fun removeNullValues(originalMap: Map<*, *>): Map<String, Any> {
            val cleanedMap: MutableMap<String, Any> = mutableMapOf()

            for (entry in originalMap.entries) {
                var value = entry.value
                if (value is Map<*, *>) {
                    // Recursively remove null values from nested maps
                    value = removeNullValues(value)
                }
                if (value != null && entry.key is String) {
                    cleanedMap[entry.key as String] = value
                }
            }

            return cleanedMap
        }

        /**
         * Generates the UUID for the user.
         * @return The UUID for the user.
         */
        private fun generateRandom(): String {
            return Math.random().toString()
        }

        /**
         * Generates the URL for the event.
         * @return The URL for the event.
         */
        private fun generateEventUrl(serviceContainer: ServiceContainer): String {
            return serviceContainer.resolveScheme() + "://" + serviceContainer.resolveHost(
                HttpMethods.POST
            ) + UrlEnum.EVENTS.url
        }

        /**
         * Generates a message ID for the event. The message ID is a combination of the UUID and the current timestamp.
         * @param uuid The UUID of the user.
         * @return The message ID.
         */
        private fun generateMsgId(uuid: String?): String {
            return uuid + "-" + Calendar.getInstance().timeInMillis
        }

        /**
         * Returns the payload data for the debugger event.
         * @param eventProps The properties for the debugger event.
         * @return Map containing the payload data.
         */
        fun getDebuggerEventPayload(
            eventProps: Map<String, Any> = emptyMap(),
            serviceContainer: ServiceContainer
        ): Map<String, Any> {

            val settingsManager = serviceContainer.getSettingsManager()

            // Compute UUID like Node: if absent, generate using accountId and sdkKey; else use provided
            val accountId = settingsManager?.accountId
            val sdkKey = settingsManager?.sdkKey
            val computedUuid = if (!eventProps.containsKey("uuid")) {
                val userKey = "${accountId}_${sdkKey}"
                UUIDUtils.getUUID(userKey, accountId.toString())
            } else {
                eventProps["uuid"].toString()
            }

            val properties = getEventBasePayload(
                null,
                null,
                computedUuid,
                EventEnum.VWO_DEBUGGER_EVENT.value,
                null,
                null,
                serviceContainer,
                false,
                0,
                false
            )

            // Ensure visId explicitly matches computed UUID
            properties.d?.visId = computedUuid

            // Set debugger event specific properties
            properties.d?.event?.props = Props()

            // Set session ID if provided, else generate one
            val sessionId = (eventProps["sId"] as? Long) ?: FMEConfig.generateSessionId()
            properties.d?.sessionId = sessionId
            properties.d?.event?.props?.let { props ->
                val envKey = settingsManager?.sdkKey ?: ""
                val map = mapOf(VWO_FS_ENVIRONMENT to envKey)
                props.setAdditionalProperties(map)
                props.setEnvKey(envKey)
            }

            // Add all event properties to the payload
            val vwoMeta: MutableMap<String, Any> = mutableMapOf()
            vwoMeta.putAll(eventProps)

            // Ensure uuid is present in vwoMeta similar to Node implementation
            properties.d?.visId?.let { visId ->
                vwoMeta["uuid"] = visId
            }
            // Mirror sessionId into vwoMeta if not provided in eventProps
            if (!eventProps.containsKey("sId")) {
                properties.d?.sessionId?.let { sId -> vwoMeta["sId"] = sId }
            }

            // Static/meta fields
            vwoMeta["a"] = settingsManager?.accountId ?: ""
            vwoMeta["product"] = PRODUCT_NAME
            vwoMeta["sn"] = SDKMetaUtil.sdkName
            vwoMeta["sv"] = SDKMetaUtil.sdkVersion
            vwoMeta["pt"] = Constants.PLATFORM
            // Add eventId generated from sdkKey
            vwoMeta["eventId"] = UUIDUtils.getRandomUUID(settingsManager?.sdkKey ?: "")

            properties.d?.event?.props?.setVwoMeta(vwoMeta)

            val payload: Map<*, *> = WingifyClient.objectMapper.convertValue(
                properties,
                MutableMap::class.java
            )
            return removeNullValues(payload)
        }

        /**
         * Creates the headers for the request. Adds the user agent and IP address to the headers if they are not null or empty.
         * @param userAgent The user agent of the user.
         * @param ipAddress The IP address of the user.
         * @return Map containing the headers.
         */
        fun createHeaders(
            userAgent: String?,
            ipAddress: String?
        ): MutableMap<String, String> {
            val headers: MutableMap<String, String> = HashMap()
            if (!userAgent.isNullOrEmpty())
                headers[HeadersEnum.USER_AGENT.header] = userAgent
            if (!ipAddress.isNullOrEmpty())
                headers[HeadersEnum.IP.header] = ipAddress
            return headers
        }
    }

}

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
package com.wingify.services

import com.wingify.ServiceContainer
import com.wingify.WingifyClient
import com.wingify.constants.Constants
import com.wingify.enums.ApiEnum
import com.wingify.interfaces.networking.HttpMethods
import com.wingify.models.Settings
import com.wingify.models.schemas.SettingsSchema
import com.wingify.models.user.WingifyInitOptions
import com.vwo.packages.logger.enums.LogLevelEnum
import com.wingify.packages.network_layer.manager.NetworkManager
import com.wingify.packages.network_layer.models.RequestModel
import com.wingify.providers.StorageProvider
import com.wingify.utils.FunctionUtil.getFormattedErrorMessage
import com.wingify.utils.NetworkUtil
import com.wingify.utils.SDKMetaUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.net.URL
import kotlin.collections.set

/**
 * Manages settings for the VWO SDK.
 *
 * This class is responsible for handling and managing the settings required for the VWO SDK to
 * operate correctly. It initializes and stores settings based on the provided initialization
 * options.
 */
class SettingsManager(
    internal val options: WingifyInitOptions,
    // Snapshotted by init() before any async work; [options] stays mutable, so reading it here
    // after an await could bind this manager to a different account than the client it serves.
    val accountId: Int?,
    val sdkKey: String?,
) {
    /** Compatibility overload for callers that construct a manager outside init(). */
    constructor(options: WingifyInitOptions) : this(options, options.accountId, options.sdkKey)

    var serviceContainer: ServiceContainer? = null

    private val fetchMutex = Mutex()

    private val coroutineScope = CoroutineScope(Dispatchers.IO)

    private val cachedSettingsExpiryInterval = options.cachedSettingsExpiryTime
    private val networkTimeout = Constants.SETTINGS_TIMEOUT.toInt()
    var hostname: String

    internal var isSettingsValid = false

    internal var settingsFetchTime: Long = 0

    @JvmField
    var port: Int = 0

    @JvmField
    var protocol: String = Constants.HTTPS_PROTOCOL

    internal var isGatewayHostValid = false

    init {
        if (options.gatewayService.isNotEmpty()) {
            try {
                val parsedUrl: URL
                val gatewayServiceUrl = options.gatewayService["url"].toString()
                val gatewayServiceProtocol = options.gatewayService["protocol"]
                val gatewayServicePort = options.gatewayService["port"]
                parsedUrl =
                    if (gatewayServiceUrl.startsWith("http://") || gatewayServiceUrl.startsWith("https://")) {
                        URL(gatewayServiceUrl)
                    } else if (gatewayServiceProtocol != null
                        && gatewayServiceProtocol.toString().isNotEmpty()
                    ) {
                        URL("${normalizeProtocol(gatewayServiceProtocol.toString())}://$gatewayServiceUrl")
                    } else {
                        URL("https://$gatewayServiceUrl")
                    }
                this.hostname = parsedUrl.host
                this.protocol = parsedUrl.protocol
                val explicitProtocol = gatewayServiceProtocol?.toString()?.let { normalizeProtocol(it) }
                if (!explicitProtocol.isNullOrEmpty()) {
                    this.protocol = explicitProtocol
                }
                if (parsedUrl.port != -1) {
                    this.port = parsedUrl.port
                } else if (gatewayServicePort != null && !gatewayServicePort.toString().isEmpty()) {
                    this.port = gatewayServicePort.toString().toInt()
                }
                isGatewayHostValid = true
            } catch (e: Exception) {
                serviceContainer?.getLoggerService()?.log(
                    LogLevelEnum.ERROR,
                    "Error occurred while parsing gateway service URL: " + e.message
                )
                isGatewayHostValid = false
                hostname = Constants.HOST_NAME
            }
        } else {
            this.hostname = Constants.HOST_NAME
        }
    }

    private fun normalizeProtocol(protocol: String): String =
        protocol.trim().removeSuffix("://")

    /**
     * Fetches settings from the server
     */
    private fun fetchFromCacheOrServer(): String? {
        try {
            var responseString: String?

            if (canUseCachedSettings()) {
                responseString = getCachedSetting()
                if (responseString.isNullOrEmpty()) {
                    responseString = fetchAndCacheServerSettings()
                } else {
                    // async fetch settings doesn't care about cacheExpiry time
                    if (fetchMutex.tryLock()) {
                        coroutineScope.launch {
                            try {
                                fetchAndCacheServerSettings()
                            } finally {
                                fetchMutex.unlock()
                            }
                        }
                    }
                }
            } else {
                responseString = fetchAndCacheServerSettings()
                // A stale snapshot beats failing init when the device is offline, so fall back
                // to the last good copy even when caching is off (expiry 0) or it has expired.
                if (responseString.isNullOrEmpty()) {
                    responseString = getCachedSetting()?.takeUnless { it.isEmpty() }
                }
            }
            return responseString
        } catch (e: Exception) {

            LoggerService.errorLog(
                key = "ERROR_FETCHING_SETTINGS",
                data = mapOf(Constants.ERR to getFormattedErrorMessage(e)),
                debugData = mapOf("an" to Constants.MOBILE_STORAGE),
                shouldSendToVWO = true,
                serviceContainer = serviceContainer
            )
        }
        return null
    }

    private fun fetchAndCacheServerSettings(
        endpoint: String = Constants.SETTINGS_ENDPOINT,
    ): String? {
        val response: String? = fetchSettings(endpoint)
        if (response == null) return null
        if (isJSONValidSettings(response)) {
            updateSettingsCache(response)
            return response
        }
        LoggerService.errorLog(
            key = "INVALID_SETTINGS_SCHEMA",
            data = mapOf(Constants.ERR to "Setting is invalid"),
            debugData = mapOf(
                "an" to if (endpoint == Constants.SETTINGS_PULL_ENDPOINT) {
                    ApiEnum.UPDATE_SETTINGS.value
                } else {
                    ApiEnum.INIT.value
                }
            ),
            shouldSendToVWO = true,
            serviceContainer = serviceContainer
        )
        return null
    }

    private fun isJSONValidSettings(response: String): Boolean {
        return try {
            val settings = WingifyClient.objectMapper.readValue(response, Settings::class.java)
            isSettingsAcceptable(settings)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Returns whether settings are usable. During panic mode the backend may return partial
     * settings (e.g. empty campaigns); accept them when `sdkMetaInfo.panic` is present so the
     * SDK can latch panic and block client APIs until full settings are fetched.
     */
    internal fun isSettingsAcceptable(settings: Settings): Boolean {
        if (SettingsSchema().isSettingsValid(settings)) return true
        return settings.sdkMetaInfo?.panic != null
    }

    private fun updateSettingsCache(responseString: String) {
        val accId = accountId
        val sdkKeyForAccount = sdkKey
        if (accId == null || sdkKeyForAccount == null) return
        StorageProvider.settingsStore?.saveSettings(responseString, accId, sdkKeyForAccount)
        val expiryTime = System.currentTimeMillis() + cachedSettingsExpiryInterval
        StorageProvider.settingsStore?.saveSettingsExpiry(expiryTime, accId, sdkKeyForAccount)
    }

    private fun getCachedSetting(): String? {
        val accId = accountId
        val sdkKeyForAccount = sdkKey
        if (accId == null || sdkKeyForAccount == null) return null

        return StorageProvider.settingsStore?.getSettings(accId, sdkKeyForAccount)
    }

    private fun canUseCachedSettings(): Boolean {
        val accId = accountId
        val sdkKeyForAccount = sdkKey
        if (cachedSettingsExpiryInterval == 0 || accId == null || sdkKeyForAccount == null) return false

        return isCachedSettingValid(accId, sdkKeyForAccount)
    }

    private fun isCachedSettingValid(accId: Int, sdkKeyForAccount: String): Boolean {
        val expiryTime =
            StorageProvider.settingsStore?.getSettingsExpiry(accId, sdkKeyForAccount) ?: -1
        return expiryTime != -1L && System.currentTimeMillis() <= expiryTime
    }

    /**
     * Fetches settings from the server.
     *
     * @param endpoint Path to GET (`v2-settings` or `v2-pull`).
     * @return settings JSON, or null on failure.
     */
    private fun fetchSettings(endpoint: String = Constants.SETTINGS_ENDPOINT): String? {
        require(!(sdkKey == null || accountId == null)) { "SDK Key and Account ID are required to fetch settings. Aborting!" }

        val options = NetworkUtil().getSettingsPath(sdkKey, accountId)
        options["api-version"] = "3"

        if (NetworkManager.config?.developmentMode != true) {
            options["s"] = "prod"
        }
        options["sn"] = SDKMetaUtil.sdkName
        options["sv"] = SDKMetaUtil.sdkVersion
        options["pt"] = Constants.PLATFORM

        try {
            val startTime = System.currentTimeMillis()
            val service = serviceContainer ?: ServiceContainer(this, this.options, Settings(), null)
            val request = RequestModel(
                service.resolveHost(HttpMethods.GET),
                HttpMethods.GET.value,
                endpoint,
                options,
                null,
                null,
                service.resolveScheme(),
                port
            )
            request.timeout = networkTimeout

            val response = NetworkManager.get(request, service)
            if (response?.statusCode != 200) {
                serviceContainer?.getLoggerService()?.log(
                    LogLevelEnum.ERROR,
                    "ERROR_FETCHING_SETTINGS",
                    object : HashMap<String?, String?>() {
                        init {
                            put("err", response?.error.toString())
                        }
                    })
                return null
            }

            settingsFetchTime = System.currentTimeMillis() - startTime
            // Handle object instead of jsonarray
            var responseData = response?.data
            responseData = setFeaturesIfEmpty(responseData)

            return responseData
        } catch (e: Exception) {
            LoggerService.errorLog(
                key = "ERROR_FETCHING_SETTINGS",
                data = mapOf(Constants.ERR to getFormattedErrorMessage(e)),
                debugData = mapOf(
                    "an" to if (endpoint == Constants.SETTINGS_PULL_ENDPOINT) {
                        ApiEnum.UPDATE_SETTINGS.value
                    } else {
                        ApiEnum.INIT.value
                    }
                ),
                shouldSendToVWO = false,
                serviceContainer = serviceContainer
            )
            return null
        }
    }

    private fun setFeaturesIfEmpty(responseData: String?): String? {
        if (responseData == null) return null

        val settingsJson = WingifyClient.objectMapper.readTree(responseData)

        // If features is an object (empty or not), convert it to an empty array
        if (settingsJson.isJsonObject &&
            settingsJson.asJsonObject.has("features") &&
            settingsJson.asJsonObject.get("features").isJsonObject
        ) {
            settingsJson.asJsonObject.add("features", WingifyClient.objectMapper.createArrayNode())
        }

        // If campaigns is an object (empty or not), convert it to an empty array
        if (settingsJson.isJsonObject &&
            settingsJson.asJsonObject.has("campaigns") &&
            settingsJson.asJsonObject.get("campaigns").isJsonObject
        ) {
            settingsJson.asJsonObject.add("campaigns", WingifyClient.objectMapper.createArrayNode())
        }

        return WingifyClient.objectMapper.writeValueAsString(settingsJson)
    }

    /**
     * Fetches settings from the server
     * @param forceFetch forceFetch, if pooling - true, else - false
     * @param endpoint Path to GET. Panic force-refresh uses [Constants.SETTINGS_PULL_ENDPOINT].
     * @return settings
     */
    fun getSettings(
        forceFetch: Boolean,
        endpoint: String = Constants.SETTINGS_ENDPOINT,
    ): String? {
        if (forceFetch) {
            val source = if (endpoint == Constants.SETTINGS_PULL_ENDPOINT) "v2-pull" else "ServerPoll"
            serviceContainer?.getLoggerService()
                ?.log(LogLevelEnum.INFO, "Settings: Fetched from: $source")
            return fetchAndCacheServerSettings(endpoint)
        } else {
            try {
                val settings = fetchFromCacheOrServer()
                if (settings == null) {
                    LoggerService.errorLog(
                        key = "ERROR_FETCHING_SETTINGS",
                        data = mapOf(Constants.ERR to "Settings is null"),
                        debugData = mapOf("an" to ApiEnum.INIT.value),
                        shouldSendToVWO = false,
                        serviceContainer = serviceContainer
                    )
                    return null
                }
                val parsedSettings = WingifyClient.objectMapper.readValue(settings, Settings::class.java)
                isSettingsValid = isSettingsAcceptable(parsedSettings)
                if (isSettingsValid) {
                    return settings
                } else {
                    LoggerService.errorLog(
                        key = "INVALID_SETTINGS_SCHEMA",
                        data = mapOf(Constants.ERR to "Setting is invalid"),
                        debugData = mapOf("an" to ApiEnum.INIT.value),
                        shouldSendToVWO = true,
                        serviceContainer = serviceContainer
                    )
                    return null
                }
            } catch (e: Exception) {
                LoggerService.errorLog(
                    key = "INVALID_SETTINGS_SCHEMA",
                    data = mapOf(Constants.ERR to getFormattedErrorMessage(e)),
                    debugData = mapOf("an" to ApiEnum.INIT.value),
                    shouldSendToVWO = true,
                    serviceContainer = serviceContainer
                )
                return null
            }
        }
    }
}

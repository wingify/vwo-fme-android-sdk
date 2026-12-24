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
import com.wingify.models.user.WingifyInitOptions
import com.wingify.models.user.WingifyUserContext
import com.vwo.packages.logger.enums.LogLevelEnum
import com.wingify.services.LoggerService

/**
 * Utility class for managing user IDs and device IDs.
 *
 * This class provides methods to get the effective user ID based on the
 * VWO initialization options, returning either the provided userId or
 * a generated device ID as fallback.
 */
object UserIdUtil {

    private val deviceIdUtil: DeviceIdUtil = DeviceIdUtil()

    /**
     * Gets the effective user ID based on the context and initialization options.
     *
     * @param userContext The VWO user context
     * @param options The VWO initialization options
     * @param deviceIdUtil Optional DeviceIdUtil instance for testing
     * @return The effective user ID (either provided userId or generated deviceId), or null if neither is available
     */
    fun getUserId(
        userContext: WingifyUserContext?,
        options: WingifyInitOptions?,
        serviceContainer: ServiceContainer,
        deviceIdUtil: DeviceIdUtil = this.deviceIdUtil
    ): String? {
        if (userContext?.hasConsented == false) return null

        if (options?.isAliasingEnabled == true) {

            if (options.gatewayService.isNotEmpty()) {

                val userId =
                    AliasIdentityManager(serviceContainer).maybeGetAliasAwareUserIdSync(userContext)
                if (userContext != null && !userId.isNullOrEmpty()) {
                    // try to use the ID from gateway, if not found fallback to existing logic
                    return userId
                }
            } else {

                serviceContainer.getLoggerService()
                    ?.log(LogLevelEnum.ERROR, "INVALID_GATEWAY_URL", null)
            }
        }

        val pickedId = userIdOrDeviceId(userContext, options, deviceIdUtil)
        if (!userContext?.id.isNullOrEmpty()) {
            LoggerService.infoLog(
                key = "USER_ID_INFO",
                data = mapOf("id" to (userContext?.id ?: "")),
                context = userContext,
                serviceContainer = serviceContainer
            )
            return pickedId
        }

        // If no user ID is provided and device ID is enabled in context, generate device ID
        if (userContext?.shouldUseDeviceIdAsUserId == true && options?.context != null) {
            LoggerService.infoLog(
                key = "USER_ID_INFO",
                data = mapOf("id" to (pickedId ?: "")),
                context = userContext,
                serviceContainer = serviceContainer
            )
            return pickedId
        }

        // Return null if no user ID is available and device ID is not enabled
        LoggerService.infoLog(
            key = "USER_ID_NULL",
            serviceContainer = serviceContainer
        )
        return null
    }

    /**
     * Checks if an effective user ID is available based on the context and options.
     *
     * @param userContext The VWO user context
     * @param options The VWO initialization options
     * @param deviceIdUtil Optional DeviceIdUtil instance for testing
     * @return True if an effective user ID is available, false otherwise
     */
    fun isUserIdAvailable(
        userContext: WingifyUserContext?,
        options: WingifyInitOptions?,
        deviceIdUtil: DeviceIdUtil = this.deviceIdUtil,
        serviceContainer: ServiceContainer
    ): Boolean {
        return getUserId(userContext, options, serviceContainer, deviceIdUtil) != null
    }

    /**
     * User id when set, otherwise the device id when that fallback is enabled.
     * Does not log, so callers on the logging path can use it without re-entering [getUserId].
     *
     * @param userContext User whose `id` is preferred.
     * @param options Init options used to read device id from app context.
     * @param deviceIdUtil Device-id source; defaults to the singleton.
     * @return User id, device id when that fallback is enabled, or `null`.
     */
    internal fun userIdOrDeviceId(
        userContext: WingifyUserContext?,
        options: WingifyInitOptions?,
        deviceIdUtil: DeviceIdUtil = this.deviceIdUtil,
    ): String? {
        if (!userContext?.id.isNullOrEmpty()) return userContext?.id
        if (userContext?.shouldUseDeviceIdAsUserId != true) return null
        val appContext = options?.context ?: return null
        return deviceIdUtil.getDeviceId(appContext)
    }
} 
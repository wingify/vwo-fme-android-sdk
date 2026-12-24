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
package com.wingify.models.user

import com.wingify.ServiceContainer
import com.wingify.utils.DeviceIdUtil
import com.wingify.utils.UUIDUtils.getUUID

/**
 * User context for Wingify SDK operations.
 *
 * Encapsulates information about a user, including their ID, custom variables,
 * custom attributes, variation targeting variables, and bucketing options.
 */
open class WingifyUserContext {

    var id: String? = null

    var customVariables: MutableMap<String, Any> = HashMap()

    /**
     * Account custom attributes for pre-segmentation and automatic post-segmentation.
     *
     * Keys should match the account allow-list in settings (`customAttributes`); unknown
     * keys are ignored. Providing a subset of allow-listed keys is valid.
     * Validated values are attached automatically on `vwo_variationShown`.
     */
    var customAttributes: MutableMap<String, Any> = HashMap()

    var postSegmentationVariables: List<String>? = null

    var variationTargetingVariables: MutableMap<String, Any> = HashMap()

    internal var sessionId: Long = FMEConfig.generateSessionId()

    var vwo: GatewayService? = null

    /**
     * Use device ID as user ID when user ID is not provided.
     * When enabled, the SDK will generate a persistent device ID and use it as the user ID.
     * This option is useful when explicit user identification is not available.
     */
    var shouldUseDeviceIdAsUserId: Boolean = false

    /**
     * Custom bucketing seed to control variation assignment independently of userId.
     *
     * When isCustomBucketingSeed is enabled in [WingifyInitOptions] and this value is provided,
     * the SDK will use this seed for bucketing decisions instead of userId.
     *
     * Use cases:
     * - Household consistency: Use familyId to assign same variation to all family members
     * - Account-level testing: Use accountId for all users under same account
     * - Device consistency: Use deviceId for same variation across user's devices
     * - Session-based testing: Use sessionId to maintain consistency within a session
     */
    var bucketingSeed: String? = null

    /**
     * Whether the user has consented to data being sent to Wingify servers.
     *
     * Defaults to `true` for backward compatibility. When `false`, the SDK is no-op for
     * this user only: no flag decision, disabled flag, default variables, no user events.
     *
     * This property is a flag only. To withdraw consent and delete stored decisions, call
     * [com.wingify.WingifyClient.setHasConsented]. A plain `false` assignment still wipes
     * on the first later gated API call once the user can be identified; later denied
     * calls skip the wipe. Setting `true` does not restore deleted data.
     *
     * Java: `userContext.setHasConsented(false)` updates the flag only;
     * `client.setHasConsented(context, false)` also deletes stored decisions.
     *
     * @see com.wingify.WingifyClient.setHasConsented
     */
    var hasConsented: Boolean = true

    internal fun getUuid(serviceContainer: ServiceContainer): String {
        return getUUID(
            this.id.toString(),
            serviceContainer.getSettingsManager()?.accountId?.toString(),
        )
    }

    /**
     * @return The qualified id from either [id] or a generated device id when [shouldUseDeviceIdAsUserId] is enabled.
     */
    fun getIdBasedOnSpecificCondition(): String? {
        if (id != null) return id
        return if (shouldUseDeviceIdAsUserId) DeviceIdUtil().getDeviceId() else id
    }

    /**
     * Creates an isolated copy for parallel flag evaluation.
     * Each evaluation mutates context maps independently without affecting siblings.
     */
    internal fun clone(): WingifyUserContext {
        val copy = WingifyUserContext()
        copy.id = id
        copy.customVariables = HashMap(customVariables)
        copy.customAttributes = HashMap(customAttributes)
        copy.variationTargetingVariables = HashMap(variationTargetingVariables)
        copy.postSegmentationVariables = postSegmentationVariables?.toList()
        copy.sessionId = sessionId
        copy.vwo = vwo?.let { gateway ->
            GatewayService().apply {
                location = gateway.location?.toMap()
                userAgent = gateway.userAgent?.toMap()
            }
        }
        copy.shouldUseDeviceIdAsUserId = shouldUseDeviceIdAsUserId
        copy.bucketingSeed = bucketingSeed
        copy.hasConsented = hasConsented
        return copy
    }
}

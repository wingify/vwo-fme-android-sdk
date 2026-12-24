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

import com.google.gson.annotations.JsonAdapter
import com.google.gson.annotations.SerializedName
import com.wingify.WingifyClient
import com.wingify.utils.CustomAttributeKeysAdapter

/**
 * Represents VWO settings.
 *
 * This class serves as a container for various settings and configurations used by the VWO SDK.
 */
class Settings {
    @SerializedName("features")
    var features: List<Feature> = emptyList()

    @SerializedName("accountId")
    var accountId: Int? = null

    @SerializedName("groups")
    var groups: Map<String, Groups>? = null

    @SerializedName("campaignGroups")
    var campaignGroups: Map<String, Int>? = null

    @SerializedName("isNBv2")
    var isNBv2: Boolean = false

    @SerializedName("campaigns")
    var campaigns: List<Campaign>? = null

    @SerializedName("isNB")
    var isNB: Boolean = false

    @SerializedName("sdkKey")
    var sdkKey: String? = null

    @SerializedName("version")
    var version: Int? = null

    /** DaCDN snapshot timestamp. Preferred over [version] for stale-settings checks. */
    @JsonAdapter(FlexibleLongAdapter::class)
    @SerializedName("lastUpdatedOn")
    var lastUpdatedOn: Long? = null

    @SerializedName("collectionPrefix")
    var collectionPrefix: String? = null

    @SerializedName("sdkMetaInfo")
    var sdkMetaInfo: SdkMetaInfo? = null

    @SerializedName("usageStatsAccountId")
    var usageStatsAccountId: Int? = null

    @JsonAdapter(WingifyClient.HoldoutGroupAdapter::class)
    @SerializedName("holdouts")
    var holdoutGroups: List<HoldoutGroup>? = null

    /**
     * Account-level custom attribute keys (settings key: `customAttributes`).
     *
     * Used to validate [com.wingify.models.user.WingifyUserContext.customAttributes]
     * before pre/post segmentation. Accepts a string array, object array, or keyed map.
     * Null means the field was omitted from settings (all provided keys are accepted).
     */
    @JsonAdapter(CustomAttributeKeysAdapter::class)
    @SerializedName("customAttributes")
    var customAttributeKeys: List<String>? = null

    @SerializedName("isMAU")
    var isUsageTracked: Boolean? = null

    /**
     * Internal event sampling configuration from DaCDN settings.
     *
     * Contains per-platform sampling rates for usage stats and debug events.
     * Example: `{ usage: { client: 20 }, debug: { client: 20 } }`
     */
    @SerializedName("sampling")
    var sampling: EventCategorySamplingRates? = null

    /**
     * Flags indicating whether sampling should always be applied per platform.
     *
     * Example: `{ server: false, client: false, serverless: false }`
     */
    @SerializedName("alwaysApplySampling")
    var alwaysApplySampling: AlwaysApplySampling? = null

    @JsonAdapter(RetiredFlagKeysAdapter::class)
    @SerializedName("retiredFlagKeys")
    var retiredFlagKeys: Map<String, List<String>>? = null

    @SerializedName("troubleshooting")
    var troubleshooting: TroubleshootingConfiguration? = null
}

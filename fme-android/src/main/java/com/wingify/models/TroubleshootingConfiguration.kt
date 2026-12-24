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

/**
 * DaCDN payload that turns troubleshooting uploads on and optionally names the users in scope.
 * [enabledAt] is when the mode was turned on; it is not an expiry.
 */
class TroubleshootingConfiguration {
    @SerializedName("isEnabled")
    var isEnabled: Boolean? = null

    @JsonAdapter(FlexibleLongAdapter::class)
    @SerializedName("enabledAt")
    var enabledAt: Long? = null

    @SerializedName("userIds")
    var userIds: List<String>? = null
}

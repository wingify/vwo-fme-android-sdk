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

import com.wingify.enums.DebuggerCategoryEnum
import com.wingify.enums.LogLevelEnum
import com.wingify.models.Settings
import com.wingify.models.TroubleshootingConfiguration
import com.wingify.services.TroubleshootingMode

/**
 * Builds `vwo_sdkDebug` props for a troubleshooting debug/info log.
 *
 * Copies `an`, `uuid`, and `sId` from [metadata] when present. Does not invent a uuid.
 *
 * @param key Message template key (`msg_t`).
 * @param message Rendered log text (`msg`).
 * @param data Template substitutions merged into the payload; `null` if none.
 * @param metadata Extra debug fields copied when present; `null` if none.
 * @param level Log level written as `lt`.
 * @return Event props ready for `vwo_sdkDebug`.
 */
internal fun troubleshootingEventMap(
    key: String,
    message: String,
    data: Map<String, Any>?,
    metadata: Map<String, Any>?,
    level: LogLevelEnum,
): Map<String, Any> {
    val props = mutableMapOf<String, Any>()
    data?.let { props.putAll(it) }
    metadata?.let { props.putAll(it) }
    props["msg_t"] = key
    props["msg"] = message
    props["lt"] = level.level
    props["cg"] = DebuggerCategoryEnum.TROUBLESHOOTING.key
    return props
}

/**
 * Sends [eventProps] through [send] when troubleshooting is on for [userUuid].
 *
 * @param configuration DaCDN troubleshooting payload; `null` skips the send.
 * @param userUuid Hashed uuid to gate against; blank is account-level.
 * @param eventProps Payload from [troubleshootingEventMap].
 * @param send Upload callback invoked only when the gate passes.
 */
internal fun dispatchTroubleshootingLog(
    configuration: TroubleshootingConfiguration?,
    userUuid: String?,
    eventProps: Map<String, Any>,
    send: (Map<String, Any>) -> Unit,
) {
    val settings = Settings().apply { troubleshooting = configuration }
    if (!TroubleshootingMode(settings).isEnabledForUuid(userUuid)) return
    send(eventProps)
}

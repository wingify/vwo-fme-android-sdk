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

import com.wingify.models.Settings

/**
 * Decides whether SDK debug/info logs may be uploaded for a user while DaCDN troubleshooting is on.
 *
 * @param settings SDK settings that may contain the troubleshooting payload.
 */
class TroubleshootingMode(
    private val settings: Settings?,
) {
    /**
     * True when troubleshooting is on and [userUuid] is in scope.
     * enabledAt is stored and does not expire the mode.
     *
     * @param userUuid Hashed id UserIdUtil picked; blank means account-level.
     * @return `true` when troubleshooting may upload for this uuid.
     */
    fun isEnabledForUuid(userUuid: String?): Boolean {
        val configuration = settings?.troubleshooting ?: return false
        if (configuration.isEnabled != true) return false
        return matchesUser(configuration.userIds, userUuid)
    }

    /**
     * Omitted, null, or empty userIds matches every user;
     * a blank uuid is account-level and skips the allowlist.
     *
     * @param userIds Allowlist from DaCDN; null or empty matches everyone.
     * @param userUuid Hashed uuid to match; blank skips the allowlist.
     * @return `true` when this uuid is in scope.
     */
    private fun matchesUser(userIds: List<String>?, userUuid: String?): Boolean {
        val ids = userIds ?: return true
        if (ids.isEmpty() || userUuid.isNullOrBlank()) return true
        return ids.any { it.equals(userUuid, ignoreCase = true) }
    }
}

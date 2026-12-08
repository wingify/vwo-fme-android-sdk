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
import com.wingify.models.user.WingifyUserContext
import com.vwo.packages.logger.enums.LogLevelEnum
import com.wingify.providers.ServiceContainerProvider
import com.wingify.services.LoggerService
import com.wingify.services.StorageService
import java.util.concurrent.ConcurrentHashMap

/**
 * Per-user consent gate. When [WingifyUserContext.hasConsented] is false the SDK is no-op for
 * that user: no evaluation, no user events. Init, usageStats, and debug events are not gated.
 *
 * Storage wipe is once per user id after every connector delete succeeds.
 * [setHasConsented] `(false)` and the first successful [denyUserWork] for that id
 * delete stored decisions. Later denied calls only log and return, so a denied
 * user evaluated in a loop does not rescan SharedPreferences. A failed delete
 * forgets the wipe so the next denied call retries. Granting consent, a later
 * consented API call, or [com.wingify.Wingify.clearInstance] /
 * [com.wingify.Wingify.clearAllInstances] forgets the wipe so a subsequent
 * withdraw can delete newly stored data.
 *
 * @see com.wingify.WingifyClient.setHasConsented
 * @see WingifyUserContext.hasConsented
 */
internal object ConsentGuard {

    /**
     * Identities already wiped since the last consent grant. [withdraw] skips the storage
     * scan when the key is present. Thread-safe for concurrent gated API calls.
     */
    private val wipedUserIds = ConcurrentHashMap.newKeySet<String>()

    /**
     * Returns true when [context] has withdrawn consent.
     *
     * @param context User context to check; null is treated as consented.
     * @return true when [WingifyUserContext.hasConsented] is false.
     */
    fun isDenied(context: WingifyUserContext?): Boolean = context?.hasConsented == false

    /**
     * Returns true when the caller must no-op for this user because consent is denied.
     *
     * The first denied call for an identifiable user also wipes stored decisions via
     * [withdraw]. Later denied calls for that user id only log and return. When
     * [context] is consented, forgets any prior wipe so a later withdraw can delete
     * newly stored decisions. Unidentified users are still a no-op but are not wiped
     * until [WingifyUserContext.id] or device-id fallback is set.
     *
     * @param context User context whose [WingifyUserContext.hasConsented] is checked.
     * Null is treated as consented and is not a no-op.
     * @param apiName API name included in the consent-denied log.
     * @param serviceContainer Container used for logging; may be null.
     * @return true when the caller must no-op for this user.
     */
    fun denyUserWork(
        context: WingifyUserContext?,
        apiName: String,
        serviceContainer: ServiceContainer?,
    ): Boolean {
        val user = context ?: return false
        if (user.hasConsented) {
            forgetWipedUser(user)
            return false
        }
        logConsentDenied(apiName, serviceContainer)
        withdraw(user)
        return true
    }

    /**
     * Sets [WingifyUserContext.hasConsented] and deletes stored decisions on withdraw.
     *
     * Withdrawing always sets [WingifyUserContext.hasConsented] to `false`. Without
     * [WingifyUserContext.id] or [WingifyUserContext.shouldUseDeviceIdAsUserId], logs a
     * warning and defers storage deletion until the user is identifiable (this call or
     * the first later [denyUserWork]). Granting does not restore deleted data, but clears
     * the wipe-once record so a later withdraw can delete newly stored decisions.
     * Withdrawing wipes at most once per user id until consent is granted again.
     *
     * @param context User whose consent is updated.
     * @param hasConsented `true` to grant, `false` to withdraw and delete stored decisions.
     * @param serviceContainer Container used for logging; may be null.
     * @see com.wingify.WingifyClient.setHasConsented
     */
    fun setHasConsented(
        context: WingifyUserContext,
        hasConsented: Boolean,
        serviceContainer: ServiceContainer?,
    ) {
        if (hasConsented) {
            context.hasConsented = true
            forgetWipedUser(context)
            return
        }
        context.hasConsented = false
        if (!canIdentify(context)) {
            LoggerService.log(
                LogLevelEnum.WARN,
                "USER_CONSENT_WITHDRAW_SKIPPED",
                emptyMap(),
                serviceContainer,
            )
            return
        }
        withdraw(context)
    }

    /**
     * Deletes stored decisions for [context] across every initialized [ServiceContainer].
     *
     * Does not read [WingifyUserContext.hasConsented]. No-op when the user cannot be
     * identified, or when storage was already wiped for this user id since the last
     * consent grant. Records the user in [wipedUserIds] before scanning so concurrent
     * denies skip the scan. If any [StorageService.removeDataInStorage] returns false,
     * the record is cleared so the next deny retries. Connectors that keep the default
     * [com.wingify.packages.storage.Connector.remove] still count as success.
     *
     * @param context User whose stored decisions should be deleted.
     */
    fun withdraw(context: WingifyUserContext) {
        val key = wipeKey(context) ?: return
        if (!wipedUserIds.add(key)) return
        var allRemoved = true
        for (container in ServiceContainerProvider.getAllServiceContainers().values) {
            if (!StorageService(container).removeDataInStorage(featureKey = null, context)) {
                allRemoved = false
            }
        }
        if (!allRemoved) wipedUserIds.remove(key)
    }

    /**
     * Clears the in-memory wipe-once record so the next [withdraw] scans storage again.
     *
     * Does not restore deleted decisions. Called when SDK instances are torn down so
     * a later deny after re-init wipes newly stored data. Tests also use this to isolate cases.
     */
    fun clearWipedUserIds() {
        wipedUserIds.clear()
    }

    /**
     * Logs that user consent was denied for [apiName].
     *
     * @param apiName API that was blocked.
     * @param serviceContainer Container used for logging; may be null.
     */
    fun logConsentDenied(apiName: String, serviceContainer: ServiceContainer?) {
        LoggerService.log(
            LogLevelEnum.INFO,
            "USER_CONSENT_DENIED",
            mapOf("apiName" to apiName),
            serviceContainer,
        )
    }

    /**
     * Returns true when stored decisions can be keyed to this user.
     *
     * @param context User context providing [WingifyUserContext.id] or a device-id fallback.
     * @return true when [WingifyUserContext.id] is set or device-id fallback is enabled.
     */
    private fun canIdentify(context: WingifyUserContext): Boolean = wipeKey(context) != null

    /**
     * Forgets that [context] was already wiped so the next [withdraw] deletes storage again.
     *
     * @param context User whose wipe-once record should be cleared.
     */
    private fun forgetWipedUser(context: WingifyUserContext) {
        wipeKey(context)?.let { wipedUserIds.remove(it) }
    }

    /**
     * Identity used to record a storage wipe for [context].
     *
     * [WingifyUserContext.id] wins when set. Device-id fallback uses [DEVICE_WIPE_KEY]
     * so later denied calls skip the SharedPreferences scan without resolving Android id.
     *
     * @param context User whose wipe identity is resolved.
     * @return User id, the device-id sentinel, or null when unidentified.
     */
    private fun wipeKey(context: WingifyUserContext): String? {
        val id = context.id
        if (!id.isNullOrEmpty()) return id
        if (context.shouldUseDeviceIdAsUserId) return DEVICE_WIPE_KEY
        return null
    }
}

/**
 * Wipe identity for users that rely on [WingifyUserContext.shouldUseDeviceIdAsUserId]
 * without an explicit id. Unlikely to collide with a real user id.
 */
private const val DEVICE_WIPE_KEY = "\u0000device"

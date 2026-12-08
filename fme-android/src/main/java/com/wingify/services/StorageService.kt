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
import com.wingify.constants.Constants
import com.wingify.enums.ApiEnum
import com.wingify.models.Feature
import com.wingify.models.user.WingifyUserContext
import com.wingify.packages.storage.Connector
import com.wingify.utils.AliasIdentityManager
import com.wingify.utils.DeviceIdUtil
import com.wingify.utils.KeyedLockUtil

/**
 * Provides data storage and retrieval services.
 *
 * This class is responsible for managing the storage and retrieval of data used by the application,
 * such as user preferences, application state, or other persistent information.
 */
class StorageService(private val serviceContainer: ServiceContainer? = null) {

    /**
     * Retrieves data from storage based on the feature key and user ID.
     * @param featureKey The key to identify the feature data.
     * @param context The context model containing at least an ID.
     * @return The data retrieved or an error/storage status enum.
     */
    fun getDataInStorage(featureKey: String?, context: WingifyUserContext): Map<String, Any>? {
        val storageInstance = serviceContainer?.storage?.getConnector() ?: return null
        try {
            val result =
                (storageInstance as Connector).get(featureKey, context.id) as? Map<String, Any>
            return result
        } catch (e: Exception) {
            LoggerService.errorLog(
                key = "ERROR_READING_STORED_DATA_IN_STORAGE",
                data = mapOf(Constants.ERR to e.toString()),
                debugData = mapOf(
                    "an" to ApiEnum.GET_FLAG.value,
                    "uuid" to context.getUuid(serviceContainer = serviceContainer)
                ),
                shouldSendToVWO = true,
                serviceContainer = serviceContainer
            )
            return null
        }
    }

    /**
     * Stores data in the storage.
     * @param data The data to be stored as a map.
     * @return true if data is successfully stored, otherwise false.
     */
    fun setDataInStorage(data: Map<String, Any>): Boolean {
        val featureKey = data["featureKey"]?.toString() ?: return false
        val userId = data[Constants.USER_ID]?.toString()
        val container = serviceContainer ?: return false
        return container.withFlagLock(featureKey, userId) {
            // Wipe locks by user id. The feature lock does not cover remove(featureKey = null).
            KeyedLockUtil.withLock(storageLockKey(userId, featureKey)) {
                val storageInstance =
                    container.storage?.getConnector() ?: return@withLock false
                try {
                    (storageInstance as Connector).set(data)
                    true
                } catch (e: Exception) {
                    false
                }
            }
        }
    }

    fun updateDataInStorage(
        feature: Feature?,
        context: WingifyUserContext,
        data: Map<String, Any>
    ): Boolean {
        if (feature == null) return false
        val featureKey = feature.key ?: return false
        val container = serviceContainer ?: return false
        val userId = storageUserId(context)

        return container.withFlagLock(featureKey, context.id) {
            // Same user-id lock as set and remove, inside the released feature lock.
            KeyedLockUtil.withLock(storageLockKey(userId, featureKey)) {
                val existingData =
                    getDataInStorage(featureKey = featureKey, context = context)?.toMutableMap()
                        ?: return@withLock false

                existingData["featureKey"] = featureKey
                existingData["userId"] = "${context.id}"

                data.keys.forEach { key ->
                    val value = data[key]
                    if (value != null) existingData[key] = value
                }

                val storageInstance =
                    container.storage?.getConnector() ?: return@withLock false
                try {
                    (storageInstance as Connector).set(existingData)
                    true
                } catch (e: Exception) {
                    false
                }
            }
        }
    }

    /**
     * Removes stored data for a user.
     *
     * Uses [context.id] when set, otherwise the device id when
     * [WingifyUserContext.shouldUseDeviceIdAsUserId] is true. Does not call the alias gateway.
     * When [featureKey] is null, deletes all stored decisions for that user and, if aliasing
     * is enabled, that user's local identity-store mapping.
     *
     * @param featureKey Feature to delete, or null for all features for this user.
     * @param context The user context containing at least an ID.
     * @return false if there is no user id or connector; true if remove completed
     * without throwing (including empty storage and connectors that do not override
     * [Connector.remove]).
     */
    fun removeDataInStorage(featureKey: String?, context: WingifyUserContext): Boolean {
        val userId = storageUserId(context)
        if (userId.isNullOrEmpty()) return false
        val lockKey = storageLockKey(userId, featureKey)
        return KeyedLockUtil.withLock(lockKey) {
            val storageInstance =
                serviceContainer?.storage?.getConnector() ?: return@withLock false
            try {
                (storageInstance as Connector).remove(featureKey, userId)
                if (featureKey == null) clearAliasMapping(userId)
                true
            } catch (e: Exception) {
                logRemoveFailed(e.toString())
                false
            }
        }
    }

    /**
     * Resolves the local storage user id without calling the alias gateway.
     *
     * @param context User context providing [WingifyUserContext.id] or a device id.
     * @return [WingifyUserContext.id] when set, otherwise the device id when
     * [WingifyUserContext.shouldUseDeviceIdAsUserId] is true; null if neither is available.
     */
    private fun storageUserId(context: WingifyUserContext): String? {
        if (!context.id.isNullOrEmpty()) return context.id
        if (!context.shouldUseDeviceIdAsUserId) return null
        return DeviceIdUtil().getDeviceId(serviceContainer?.getInitOptions()?.context)
    }

    /**
     * Lock key shared by set, update, and remove so a consent wipe cannot race an in-flight write.
     *
     * User id is preferred because [removeDataInStorage] with a null [featureKey] deletes every
     * feature for that user. Falls back to [featureKey] when the user id is unknown.
     */
    private fun storageLockKey(userId: String?, featureKey: String?): String {
        if (!userId.isNullOrEmpty()) return userId
        return featureKey.orEmpty()
    }

    /**
     * Drops this user's rows from the alias identity store when aliasing is enabled.
     *
     * No-op when aliasing is off, storage is unavailable, or no mapping exists.
     */
    private fun clearAliasMapping(userId: String) {
        val container = serviceContainer ?: return
        if (!container.getInitOptions().isAliasingEnabled) return
        AliasIdentityManager(container).removeMappingsFor(userId)
    }

    /**
     * Logs a storage-remove failure without sending it to Wingify servers.
     *
     * @param reason Exception message from the failed [Connector.remove] call.
     */
    private fun logRemoveFailed(reason: String) {
        LoggerService.errorLog(
            key = "ERROR_REMOVING_STORED_DATA_IN_STORAGE",
            data = mapOf(Constants.ERR to reason),
            debugData = mapOf("an" to ApiEnum.SET_HAS_CONSENTED.value),
            shouldSendToVWO = false,
            serviceContainer = serviceContainer,
        )
    }
}

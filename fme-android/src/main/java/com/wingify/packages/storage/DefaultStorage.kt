/*
 * Copyright (c) 2024-2026 Wingify Software Pvt. Ltd.
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 *
 */

package com.wingify.packages.storage

import android.content.Context
import org.json.JSONObject

/**
 * A default implementation of the `LocalStorageController` interface.
 * This class provides methods for storing and retrieving data from the device's
 * local storage using SharedPreferences. It uses a default storage key to store
 * the data and provides methods for accessing and managing feature keys.
 */
internal class DefaultStorage(context: Context) : LocalStorageController(context) {

    /**
     * The default storage key used to store the data.
     */
    private val DEFAULT_STORAGE_STORE_KEY = "Storage"

    /**
     * Retrieves the feature key from the storage.
     *
     * @param featureKey The key used to identify the feature.
     * @return The feature key if found, or an empty string otherwise.
     */
    fun getFeatureKey(featureKey: String): String {
        return getString(getKey(featureKey))
    }

    /**
     * Saves the feature key to the storage.
     *
     * @param featureKey The key used to identify the feature.
     * @param feature The feature value to be stored.
     */
    fun saveFeatureKey(featureKey: String, feature: String) {
        saveString(getKey(featureKey), feature)
    }

    /**
     * Clears the feature key from the storage.
     *
     * @param featureKey The key used to identify the feature.
     */
    fun clearFeatureKey(featureKey: String) {
        clearData(getKey(featureKey))
    }

    /**
     * Deletes stored decisions for [userId] under [accountSdkPrefix].
     *
     * Prefer the JSON `userId` field so ids like `1` and `user_1` do not collide.
     * Pre-1.81 payloads may omit `userId`; those rows match the storage key suffix
     * `_{userId}` under the same account/SDK prefix.
     *
     * @param accountSdkPrefix Account and SDK prefix used to build storage keys.
     * @param userId Exact user id to match in the stored JSON payload or legacy key suffix.
     */
    fun clearKeysForUser(accountSdkPrefix: String, userId: String) {
        val prefix = DEFAULT_STORAGE_STORE_KEY + accountSdkPrefix
        val legacySuffix = "_$userId"
        removeKeys { key ->
            if (!key.startsWith(prefix)) return@removeKeys false
            when (val payloadUserId = getUserIdFromPayload(getString(key))) {
                null -> key.endsWith(legacySuffix)
                else -> payloadUserId == userId
            }
        }
    }

    /**
     * Reads the `userId` field from a stored JSON payload.
     *
     * @param raw JSON string written by [MobileDefaultStorage.set].
     * @return The stored user id, or null when missing or unparseable.
     */
    private fun getUserIdFromPayload(raw: String): String? {
        if (raw.isEmpty()) return null
        return try {
            val value = JSONObject(raw).opt("userId") ?: return null
            if (value == JSONObject.NULL) return null
            value.toString().takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Generates the storage key for a given feature key.
     *
     * @param featureKey The key used to identify the feature.
     * @return The storage key.
     */
    private fun getKey(featureKey: String): String {
        return DEFAULT_STORAGE_STORE_KEY + featureKey
    }
}
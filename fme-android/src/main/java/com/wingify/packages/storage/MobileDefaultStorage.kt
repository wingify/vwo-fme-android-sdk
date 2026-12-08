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

import com.wingify.constants.Constants
import com.wingify.models.user.WingifyInitOptions
import com.vwo.packages.logger.enums.LogLevelEnum
import com.wingify.providers.StorageProvider.contextRef
import com.wingify.services.LoggerService
import com.wingify.utils.toMap
import org.json.JSONObject

/**
 * A class that provides a default implementation for storing and retrieving data* using the device's local storage.
 *
 * This class implements the `Connector` interface and uses a `DefaultStorage`
 * instance to interact with the local storage. It provides methods for setting
 * and getting data associated with feature keys and user IDs.
 */
class MobileDefaultStorage(private val initOptions: WingifyInitOptions) : Connector() {

    /**
     * The instance of `DefaultStorage` used for local storage operations.
     */
    private var storage: DefaultStorage? = null
    private val separator = "_"

    /**
     * Initializes the `MobileDefaultStorage` instance.
     *
     * This method retrieves the application context and initializes the
     * `storage` instance using the context.
     */
    fun init() {
        val context = contextRef.get()
        context?.let { storage = DefaultStorage(context) }
    }

    /**
     * Stores data associated with a feature key and userID.
     *
     * @param data A map containing the data to be stored. The map should
     * contain the following keys:
     * - "featureKey": The feature key for the data.
     * - "userId": The user ID for the data. Persisted so [remove] can match exact ids.
     * - "rolloutKey": The rollout key for the data (optional).
     * - "rolloutVariationId": The rollout variation ID for the data (optional).
     * - "experimentKey": The experiment key for the data (optional).
     * - "experimentVariationId": The experiment variation ID for the data (optional).
     * - "rolloutId": The rollout ID for the data (optional).
     * - "experimentId": The experiment ID for the data (optional).
     * - [Constants.KEY_STORAGE_CUSTOM_VARIABLES]: Caller custom variables (optional).
     * - [Constants.KEY_STORAGE_VARIATION_TARGETING_VARIABLES]: Variation targeting variables (optional).
     */
    override fun set(data: Map<String, Any>) {
        val accId = initOptions.accountId ?: return
        val sdkKey = initOptions.sdkKey ?: return
        if (storage == null) return

        val key =
            "$accId${separator}$sdkKey${separator}${data["featureKey"].toString()}$separator${data["userId"]}"

        // Create a map to store the data
        val value: MutableMap<String, Any?> = HashMap()
        data["userId"]?.let { value["userId"] = it }
        data["rolloutKey"]?.let { value["rolloutKey"] = it }
        data["rolloutVariationId"]?.let { value["rolloutVariationId"] = it }
        data["experimentKey"]?.let { value["experimentKey"] = it }
        data["experimentVariationId"]?.let { value["experimentVariationId"] = it }

        data["rolloutId"]?.let { value["rolloutId"] = it }
        data["experimentId"]?.let { value["experimentId"] = it }
        data["decisionExpiryTime"]?.let { value["decisionExpiryTime"] = it }

        // Persist the user context variables alongside the decision so that on subsequent
        // reads we can detect when the caller passes different values and re-sync storage.
        data[Constants.KEY_STORAGE_CUSTOM_VARIABLES]?.let {
            value[Constants.KEY_STORAGE_CUSTOM_VARIABLES] = wrapAsJsonObject(it)
        }
        data[Constants.KEY_STORAGE_VARIATION_TARGETING_VARIABLES]?.let {
            value[Constants.KEY_STORAGE_VARIATION_TARGETING_VARIABLES] = wrapAsJsonObject(it)
        }

        data[Constants.Holdouts.KEY_STORAGE_HOLDOUT_IDS]?.let {
            value[Constants.Holdouts.KEY_STORAGE_HOLDOUT_IDS] = it
        }
        data[Constants.Holdouts.KEY_STORAGE_NOT_IN_HOLDOUT_IDS]?.let {
            value[Constants.Holdouts.KEY_STORAGE_NOT_IN_HOLDOUT_IDS] = it
        }
        data[Constants.KEY_VARIATION_SHOWN_SENT]?.let {
            value[Constants.KEY_VARIATION_SHOWN_SENT] = it
        }

        val jsonValue = JSONObject(value)
        // Store the value in the storage
        storage?.saveFeatureKey(key, jsonValue.toString())
    }

    /**
     * Retrieves data associated with a feature key and user ID.
     *
     * @param featureKey The feature key for the data.
     * @param userId The user ID for the data.
     * @return The data if found, or null otherwise.
     */
    override fun get(featureKey: String?, userId: String?): Any? {
        val accId = initOptions.accountId ?: return null
        val sdkKey = initOptions.sdkKey ?: return null
        val key = "$accId${separator}$sdkKey${separator}${featureKey}$separator${userId}"

        if (storage == null) return null
        val stringValue = storage?.getFeatureKey(key)
        // Check if the key exists in the storage
        if (stringValue.isNullOrEmpty()) {
            LoggerService.log(
                level = LogLevelEnum.INFO,
                key = "ERROR_READING_DATA_FROM_BROWSER_STORAGE",
                map = mapOf(
                    Constants.ERR to "value not found in storage"
                ),
                serviceContainer = null
            )
            return null
        }
        return JSONObject(stringValue).toMap()
    }

    /**
     * Removes stored data for [userId].
     *
     * When [featureKey] is set, deletes that feature only. When [featureKey] is null,
     * deletes every stored decision for [userId] by matching the persisted `userId`
     * field, not the storage-key suffix.
     *
     * @param featureKey Feature to delete, or null for all features for [userId].
     * @param userId The user ID for the data.
     */
    override fun remove(featureKey: String?, userId: String?) {
        val accId = initOptions.accountId ?: return
        val sdkKey = initOptions.sdkKey ?: return
        if (storage == null || userId == null) return
        if (featureKey != null) {
            val key = "$accId$separator$sdkKey$separator$featureKey$separator$userId"
            storage?.clearFeatureKey(key)
            return
        }
        storage?.clearKeysForUser("$accId$separator$sdkKey$separator", userId)
    }

    /**
     * Wraps a [Map]/[JSONObject] value into a [JSONObject] so that nested maps are persisted as
     * structured JSON instead of `Object.toString()`. Other types are returned as-is and let the
     * default [JSONObject] handling deal with them.
     *
     * @param value Value from the storage map (typically a nested map or JSONObject).
     * @return JSONObject when [value] is a map, otherwise [value] unchanged.
     */
    private fun wrapAsJsonObject(value: Any): Any {
        return when (value) {
            is JSONObject -> value
            is Map<*, *> -> {
                val safeMap = mutableMapOf<String, Any?>()
                value.forEach { (k, v) ->
                    if (k is String) safeMap[k] = v
                }
                JSONObject(safeMap)
            }
            else -> value
        }
    }
}

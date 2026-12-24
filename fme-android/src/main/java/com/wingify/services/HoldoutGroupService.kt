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
import com.wingify.WingifyClient
import com.wingify.constants.Constants.Holdouts.VARIATION_IS_PART_OF_HOLDOUT
import com.wingify.constants.Constants.Holdouts.VARIATION_NOT_PART_OF_HOLDOUT
import com.wingify.constants.Constants.IMPRESSION_NO_FEATURE_ID
import com.wingify.decorators.StorageDecorator
import com.wingify.models.Feature
import com.wingify.models.HoldoutGroup
import com.wingify.models.Settings
import com.wingify.models.Storage
import com.wingify.models.impression.ImpressionPayload
import com.wingify.models.user.WingifyUserContext
import com.wingify.packages.decision_maker.DecisionMaker
import com.vwo.packages.logger.enums.LogLevelEnum
/**
 * Service for evaluating holdout group targeting and bucketing logic.
 *
 * This service handles the core business logic for determining if a user should be
 * excluded from features due to holdout group membership. It evaluates segmentation
 * rules and traffic percentage bucketing to determine holdout status.
 */
class HoldoutGroupService(
    private val decisionMaker: DecisionMaker,
    private val serviceContainer: ServiceContainer?
) {

    /**
     * Checks if a user should be excluded from a specific feature due to holdout group membership.
     *
     * This method evaluates all holdout groups to determine if the user should be excluded:
     * 1. Checks if holdout group applies to the feature (global or selective)
     * 2. Evaluates segmentation targeting
     * 3. Evaluates traffic percentage bucketing
     *
     * Note: Storage check for holdout decisions is handled in GetFlagAPI. This method only
     * evaluates holdout eligibility without checking or storing results internally.
     *
     * @param settings The settings containing holdout groups configuration
     * @param featureId The ID of the feature being evaluated
     * @param context The user context containing user information
     * @return HoldoutGroup? Returns the holdout group if user is in holdout, null otherwise
     */
    fun getHoldoutsFor(
        settings: Settings,
        feature: Feature,
        context: WingifyUserContext,
        storageService: StorageService,
        holdoutDecisions: MutableMap<Int, Boolean>? = null,
    ): Pair<List<HoldoutGroup>, ImpressionPayload> {

        val featureId = feature.id

        // We must check if user was already evaluated for holdouts
        val storage = getLocalStorageDataForThisFeature(
            feature = feature,
            context = context,
            storageService = storageService
        )

        val inHoldout = storage.holdoutIds?.values ?: listOf()

        val notInHoldout = storage.notInHoldoutIds?.values ?: listOf()

        val alreadyEvaluatedHoldoutIds = (inHoldout + notInHoldout)

        if (inHoldout.isNotEmpty()) {
            LoggerService.debugLog(
                key = "HOLDOUT_GROUP_FOUND_IN_STORAGE",
                data = mapOf(
                    "userId" to "${context.id}",
                    "holdoutName" to inHoldout.toString(),
                    "featureKey" to "${feature.key}"
                ),
                context = context,
                serviceContainer = serviceContainer
            )
        }

        // If no holdout groups exist, user is not in holdout
        val holdoutGroups = settings.holdoutGroups
        if (holdoutGroups.isNullOrEmpty()) {
            LoggerService.debugLog(
                key = "HOLDOUT_NOT_CONFIGURED",
                context = context,
                serviceContainer = serviceContainer
            )
            return Pair(emptyList(), ImpressionPayload())
        }

        // If no featureId provided, can only check global holdouts
        if (featureId == null) {
            serviceContainer?.getLoggerService()
                ?.log(LogLevelEnum.ERROR, "HOLDOUT_FEATURE_ID_NULL", mapOf())
        }

        val qualifiedHoldoutGroups = mutableListOf<HoldoutGroup>()
        val impressions = ImpressionPayload()

        for (holdoutGroup in holdoutGroups) {

            if (alreadyEvaluatedHoldoutIds.contains(holdoutGroup.id)) {
                // holdout was already evaluated for this {user + feature} and persisted in storage
                LoggerService.debugLog(
                    key = "HOLDOUT_SKIP_EVALUATION",
                    data = mapOf(
                        "holdoutName" to "${holdoutGroup.name}",
                        "reason" to "user ${context.id} was already evaluated for feature with id: $featureId; SKIP decision making altogether.",
                    ),
                    context = context,
                    serviceContainer = serviceContainer
                )
                continue
            }

            if (!doesHoldoutApplyToFeature(holdoutGroup, featureId)) {
                continue
            }

            // Check the in-memory map for holdouts already evaluated within this MEG cycle
            // (evaluated for a sibling feature in the same group, but not yet persisted to storage)
            val currentHoldoutId = holdoutGroup.id
            val cachedHoldoutResult = if (currentHoldoutId != null) holdoutDecisions?.get(currentHoldoutId) else null
            if (currentHoldoutId != null && holdoutDecisions != null && cachedHoldoutResult != null) {
                LoggerService.debugLog(
                    key = "HOLDOUT_SKIP_EVALUATION",
                    data = mapOf(
                        "holdoutName" to "${holdoutGroup.name}",
                        "reason" to "user ${context.id} was already evaluated for holdout in this MEG cycle (in-memory cache); cached result: $cachedHoldoutResult.",
                    ),
                    context = context,
                    serviceContainer = serviceContainer
                )
                if (cachedHoldoutResult == true) {
                    // User was determined to be IN this holdout during the current cycle; reuse result
                    qualifiedHoldoutGroups.add(holdoutGroup)
                }
                // For not-in-holdout cached result, no impression is re-added; proceed like current flow
                continue
            }

            // Evaluate segmentation targeting
            val passesSegmentation = evaluateHoldoutSegmentation(holdoutGroup, context)
            if (!passesSegmentation) {
                LoggerService.debugLog(
                    key = "HOLDOUT_SEGMENTATION_FAIL",
                    data = mapOf(
                        "userId" to "${context.id}",
                        "holdoutGroupName" to "${holdoutGroup.name}"
                    ),
                    context = context,
                    serviceContainer = serviceContainer
                )
                LoggerService.infoLog(
                    key = "SEGMENTATION_FAILED_HOLDOUT",
                    data = mapOf(
                        "holdoutId" to "${holdoutGroup.id}",
                        "userId" to "${context.id}"
                    ),
                    context = context,
                    serviceContainer = serviceContainer
                )
                holdoutGroup.id?.let { holdoutId ->
                    impressions.add(
                        campaignId = holdoutId,
                        variationId = VARIATION_NOT_PART_OF_HOLDOUT,
                        featureId = featureId ?: IMPRESSION_NO_FEATURE_ID
                    )
                    holdoutDecisions?.set(holdoutId, false)
                }
                continue
            }

            LoggerService.infoLog(
                key = "SEGMENTATION_PASSED_HOLDOUT",
                data = mapOf(
                    "holdoutId" to "${holdoutGroup.id}",
                    "userId" to "${context.id}"
                ),
                context = context,
                serviceContainer = serviceContainer
            )

            // Evaluate traffic percentage bucketing
            val shouldExcludeUser = shouldExcludeUserFromFeature(
                holdoutGroup = holdoutGroup,
                userId = context.id,
                accountId = settings.accountId,
                featureId = featureId,
                context = context,
            )

            if (shouldExcludeUser) {

                LoggerService.infoLog(
                    key = "USER_IN_HOLDOUT_GROUP",
                    data = mapOf(
                        "userId" to "${context.id}",
                        "featureId" to "$featureId",
                        "holdoutGroupName" to "${holdoutGroup.name}",
                        "featureKey" to "$featureId"
                    ),
                    context = context,
                    serviceContainer = serviceContainer
                )

                qualifiedHoldoutGroups.add(holdoutGroup)

                holdoutGroup.id?.let { holdoutId ->
                    impressions.add(
                        campaignId = holdoutId,
                        variationId = VARIATION_IS_PART_OF_HOLDOUT,
                        featureId = featureId ?: IMPRESSION_NO_FEATURE_ID
                    )
                    holdoutDecisions?.set(holdoutId, true)
                }
            } else {
                holdoutGroup.id?.let { holdoutId ->
                    impressions.add(
                        campaignId = holdoutId,
                        variationId = VARIATION_NOT_PART_OF_HOLDOUT,
                        featureId = featureId ?: IMPRESSION_NO_FEATURE_ID
                    )
                    holdoutDecisions?.set(holdoutId, false)
                }
            }

        }

        return Pair(qualifiedHoldoutGroups, impressions)
    }

    /**
     * Loads this feature's stored decision for [context], or empty [Storage] when none exists.
     *
     * @param feature Feature whose stored decision is loaded.
     * @param context User whose storage key is used.
     * @param storageService Persistence backend.
     * @return Stored decision, or empty [Storage] when none exists.
     */
    private fun getLocalStorageDataForThisFeature(
        feature: Feature,
        context: WingifyUserContext,
        storageService: StorageService
    ): Storage {
        val key = "${feature.key}"
        val storedDataMap: Map<String, Any>? =
            StorageDecorator().getFeatureFromStorage(featureKey = key, context, storageService)
        val storageMapAsString: String = WingifyClient.objectMapper.writeValueAsString(
            obj = storedDataMap?.toMap() ?: emptyMap<String, Any>()
        )
        return WingifyClient.objectMapper.readValue(
            json = storageMapAsString,
            clazz = Storage::class.java
        )
    }

    /**
     * Determines if a holdout group applies to the given feature.
     *
     * A holdout group applies to a feature if:
     * - It's a global holdout (applies to all features), OR
     * - It's a selective holdout and the featureId is in the holdout's featureIds list
     *
     * @param holdoutGroup The holdout group to check
     * @param featureId The feature ID to check against
     * @return true if the holdout applies to the feature, false otherwise
     */
    private fun doesHoldoutApplyToFeature(holdoutGroup: HoldoutGroup, featureId: Int?): Boolean {
        // Global holdouts apply to all features
        if (holdoutGroup.isGlobal == true) {
            return true
        }

        // For selective holdouts, check if featureId is in the list
        if (featureId != null) {
            val featureIds = holdoutGroup.featureIds
            if (!featureIds.isNullOrEmpty() && featureIds.contains(featureId)) {
                return true
            }
        }

        return false
    }

    /**
     * Evaluates segmentation targeting for a holdout group.
     *
     * If segments exist, this uses the existing SegmentationManager to validate
     * if the user passes the targeting rules. If no segments exist, returns true.
     *
     * @param holdoutGroup The holdout group with segments to evaluate
     * @param context The user context
     * @param settings The settings for contextual data
     * @return true if user passes segmentation (or no segments), false otherwise
     */
    private fun evaluateHoldoutSegmentation(
        holdoutGroup: HoldoutGroup,
        context: WingifyUserContext,
    ): Boolean {
        val segments = holdoutGroup.segments

        // If no segments, user passes (holdout applies to all users after bucketing)
        if (segments.isNullOrEmpty()) {
            LoggerService.infoLog(
                key = "HOLDOUT_SEGMENTATION_SKIP",
                data = mapOf(
                    "holdoutId" to "${holdoutGroup.id}",
                    "userId" to "${context.id}"
                ),
                context = context,
                serviceContainer = serviceContainer
            )
            return true
        }

        // Evaluate segments using existing segmentation logic
        val segmentationResult = serviceContainer?.getSegmentationManager()?.validateSegmentation(
            segments,
            context.customVariables
        )

        return (segmentationResult ?: false)
    }

    /**
     * Determines if a user should be excluded based on traffic percentage bucketing.
     *
     * Uses DecisionMaker with bucket key `{accountId}_{holdoutGroupId}_{userId}` for consistent assignment.
     * This matches the Node SDK format to ensure cross-platform consistency.
     * Traffic percentage (1-10) directly maps to bucket value threshold (1-100 scale).
     *
     * @param holdoutGroup The holdout group with traffic percentage
     * @param userId The user ID
     * @param accountId The account ID for bucket key generation
     * @return true if user should be excluded, false otherwise
     */
    private fun shouldExcludeUserFromFeature(
        holdoutGroup: HoldoutGroup,
        userId: String?,
        accountId: Int?,
        featureId: Int?,
        context: WingifyUserContext,
    ): Boolean {
        if (userId == null || holdoutGroup.id == null || holdoutGroup.trafficPercent == null || accountId == null) {
            return false
        }

        // Match Node SDK format: ${accountId}_${holdoutId}_${userId}
        val bucketKey = "${accountId}_${holdoutGroup.id}_$userId"
        val bucketValue = decisionMaker.getBucketValueForUser(bucketKey)
        val trafficAllocation = holdoutGroup.trafficPercent ?: 0

        val isInHoldout = bucketValue != 0 && bucketValue <= trafficAllocation

        if (isInHoldout) {
            LoggerService.infoLog(
                key = "HOLDOUT_SHOULD_EXCLUDE_USER",
                data = mapOf(
                    "userId" to userId,
                    "bucketValue" to "$bucketValue",
                    "holdoutGroupName" to "${holdoutGroup.name}",
                    "featureId" to "$featureId",
                    "percentTraffic" to "$trafficAllocation",
                    "isInHoldout" to "$isInHoldout",
                ),
                context = context,
                serviceContainer = serviceContainer
            )
        } else {
            LoggerService.debugLog(
                key = "HOLDOUT_SHOULD_NOT_EXCLUDE_USER",
                data = mapOf(
                    "userId" to (userId ?: ""),
                    "holdoutGroupName" to "${holdoutGroup.name}",
                ),
                context = context,
                serviceContainer = serviceContainer
            )
        }

        return isInHoldout
    }

}
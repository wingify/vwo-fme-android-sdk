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
import com.wingify.WingifyClient
import com.wingify.constants.Constants
import com.wingify.decorators.StorageDecorator
import com.wingify.enums.CampaignTypeEnum
import com.wingify.models.Campaign
import com.wingify.models.Feature
import com.wingify.models.Settings
import com.wingify.models.Storage
import com.wingify.models.Variation
import com.vwo.models.user.GetFlag
import com.wingify.models.user.WingifyUserContext
import com.wingify.packages.decision_maker.DecisionMaker
import com.vwo.packages.logger.enums.LogLevelEnum
import com.wingify.Wingify
import com.wingify.services.CampaignDecisionService
import com.wingify.services.HoldoutGroupService
import com.wingify.services.StorageService
import com.wingify.utils.CampaignUtil.getBucketingSeed
import kotlin.collections.iterator

/**
 * Utility object for MEG-related operations.
 *
 * This object provides helper methods for working with MEG.
 */
class MegUtil {

    private val mapper by lazy { WingifyClient.objectMapper }

    /**
     * Evaluates groups for a given feature and group ID.
     *
     * @param settings - The settings model.
     * @param feature - The feature model to evaluate.
     * @param groupId - The ID of the group.
     * @param evaluatedFeatureMap - A map containing evaluated features.
     * @param context - The context model.
     * @param shouldSendImpressionToServer When false, rollout whitelists are stashed for exposeResult.
     * @param getFlag Flag that owns deferred impressions for this evaluation.
     * @param impressionOwnerFeatureKey Feature whose exposeResult should send stashed whitelists.
     * @return The evaluation result.
     */
    fun evaluateGroups(
        settings: Settings,
        feature: Feature?,
        groupId: Int,
        evaluatedFeatureMap: MutableMap<String, Any>,
        context: WingifyUserContext,
        storageService: StorageService,
        serviceContainer: ServiceContainer,
        shouldSendImpressionToServer: Boolean = true,
        getFlag: GetFlag? = null,
        impressionOwnerFeatureKey: String? = null,
    ): Variation? {

        val featureToSkip: MutableList<String?> = ArrayList()
        val campaignMap: MutableMap<String, MutableList<Campaign>> = HashMap()

        // Tracks holdout bucket decisions made during this MEG evaluation cycle (before any are
        // persisted to storage). Keyed by holdout group ID; value is whether the user is in holdout.
        // Prevents redundant re-evaluation of the same holdout for sibling features in this group.
        val holdoutDecisions: MutableMap<Int, Boolean> = mutableMapOf()

        // get all feature keys and all campaignIds from the groupId
        val featureKeysAndGroupCampaignIds = getFeatureKeysFromGroup(settings, groupId)
        val featureKeys = featureKeysAndGroupCampaignIds["featureKeys"] as List<String>?
        val groupCampaignIds: List<String>? =
            featureKeysAndGroupCampaignIds["groupCampaignIds"] as List<String>?

        // Pass 1: check holdouts for every feature in the group before any rollout evaluation.
        for (featureKey in featureKeys!!) {
            val currentFeature = FunctionUtil.getFeatureFromKey(settings, featureKey)

            // check if the feature is already evaluated
            if (currentFeature == null || featureToSkip.contains(featureKey)) {
                continue
            }

            val storedDataMap: Map<String, Any>? =
                StorageDecorator().getFeatureFromStorage(featureKey, context, storageService)
            val storageMapAsString: String = mapper.writeValueAsString(
                storedDataMap?.toMap() ?: emptyMap<String, Any>()
            )
            val storedData: Storage? =
                mapper.readValue(storageMapAsString, Storage::class.java)

            val isInHoldout = (storedData?.holdoutIds != null)
                    && storedData.holdoutIds?.values.isNullOrEmpty().not()
            val holdoutId = storedData?.holdoutIds?.values

            if (isInHoldout && holdoutId.isNullOrEmpty().not()) {
                featureToSkip.add(featureKey)
                serviceContainer.getLoggerService()?.log(
                    level = LogLevelEnum.DEBUG,
                    key = "PART_OF_HOLDOUT_IN_MEG",
                    map = mapOf(
                        "featureKey" to featureKey,
                        "userId" to "${context.id}",
                        "holdoutId" to "$holdoutId",
                    )
                )
                continue
            }

            // check for holdout
            val hgs = HoldoutGroupService(DecisionMaker(), serviceContainer)
            val (holdoutGroups, _) = hgs.getHoldoutsFor(
                settings = settings,
                feature = currentFeature,
                context = context,
                storageService = storageService,
                holdoutDecisions = holdoutDecisions
            )

            if (holdoutGroups.isNotEmpty()) {
                featureToSkip.add(featureKey)

                val holdoutStorageMap = mutableMapOf<String, Any>()
                holdoutStorageMap["featureKey"] = featureKey
                context.id?.let { holdoutStorageMap["userId"] = it }
                holdoutStorageMap["context"] = context

                holdoutStorageMap["holdoutId"] = holdoutGroups.map { it.id }

                holdoutStorageMap["holdout"] = true
                StorageDecorator().setDataInStorage(holdoutStorageMap, storageService)

                serviceContainer.getLoggerService()?.log(
                    level = LogLevelEnum.DEBUG,
                    key = "PART_OF_HOLDOUT_IN_MEG",
                    map = mapOf(
                        "featureKey" to featureKey,
                        "userId" to "${context.id}",
                        "holdoutId" to holdoutGroups.joinToString(
                            separator = ",",
                            prefix = "[",
                            postfix = "]",
                            transform = { "${it.id}" }),
                    )
                )
            }
        }

        // Pass 2: rollouts and campaign collection only for features not in holdout.
        for (featureKey in featureKeys) {
            if (featureToSkip.contains(featureKey)) {
                continue
            }

            val currentFeature = FunctionUtil.getFeatureFromKey(settings, featureKey) ?: continue

            val isRolloutRulePassed = isRolloutRuleForFeaturePassed(
                settings,
                currentFeature,
                evaluatedFeatureMap,
                featureToSkip,
                context,
                storageService,
                serviceContainer,
                shouldSendImpressionToServer,
                getFlag,
                impressionOwnerFeatureKey ?: feature?.key,
            )
            if (isRolloutRulePassed) {
                for (feature1 in settings.features) {
                    if (feature1.key == featureKey) {
                        for (campaign in feature1.rulesLinkedCampaign) {
                            if (groupCampaignIds!!.contains(campaign.id.toString())
                                || groupCampaignIds.contains(
                                    campaign.id.toString()
                                            + "_" + campaign.variations!![0].id
                                )
                            ) {

                                campaignMap.getOrPut(featureKey) { mutableListOf() }
                                val campaigns = campaignMap[featureKey]
                                if (campaigns!!.none { it.ruleKey == campaign.ruleKey }) {
                                    campaigns.add(campaign)
                                }
                            }
                        }
                    }
                }
            }
        }

        val eligibleCampaignsMap =
            getEligibleCampaigns(settings, campaignMap, context, storageService, serviceContainer)
        val eligibleCampaigns: List<Campaign>? =
            eligibleCampaignsMap["eligibleCampaigns"] as List<Campaign>?
        val eligibleCampaignsWithStorage: List<Campaign>? =
            eligibleCampaignsMap["eligibleCampaignsWithStorage"] as List<Campaign>?

        return findWinnerCampaignAmongEligibleCampaigns(
            settings,
            feature!!.key,
            eligibleCampaigns,
            eligibleCampaignsWithStorage,
            groupId,
            context,
            storageService,
            serviceContainer
        )
    }

    /**
     * Retrieves feature keys associated with a group based on the group ID.
     *
     * @param settings - The settings model.
     * @param groupId - The ID of the group.
     * @return An object containing feature keys and group campaign IDs.
     */
    fun getFeatureKeysFromGroup(settings: Settings, groupId: Int): Map<String, List<Any>?> {
        val groupCampaignIds = CampaignUtil.getCampaignsByGroupId(settings, groupId)
        val featureKeys = CampaignUtil.getFeatureKeysFromCampaignIds(settings, groupCampaignIds)

        val result: MutableMap<String, List<Any>?> = HashMap()
        result["featureKeys"] = featureKeys
        result["groupCampaignIds"] = groupCampaignIds

        return result
    }

    /**
     * Evaluates the feature rollout rules for a given feature.
     *
     * @param settings - The settings model.
     * @param feature - The feature model to evaluate.
     * @param evaluatedFeatureMap - A map containing evaluated features.
     * @param featureToSkip - A list of features to skip during evaluation.
     * @param context - The context model.
     * @return true if the feature passes the rollout rules, false otherwise.
     */
    private fun isRolloutRuleForFeaturePassed(
        settings: Settings, feature: Feature, evaluatedFeatureMap: MutableMap<String, Any>,
        featureToSkip: MutableList<String?>, context: WingifyUserContext,
        storageService: StorageService,
        serviceContainer: ServiceContainer,
        shouldSendImpressionToServer: Boolean,
        getFlag: GetFlag?,
        impressionOwnerFeatureKey: String?,
    ): Boolean {
        val featureKey = feature.key ?: return false
        if (evaluatedFeatureMap.containsKey(featureKey) &&
            (evaluatedFeatureMap[featureKey] as Map<*, *>?)?.containsKey("rolloutId") == true
        ) {
            return true
        }

        val rollOutRules: List<Campaign> =
            FunctionUtil.getSpecificRulesBasedOnType(feature, CampaignTypeEnum.ROLLOUT)
        if (rollOutRules.isNotEmpty()) {
            var ruleToTestForTraffic: Campaign? = null

            for (rule in rollOutRules) {
                val preSegmentationResult = RuleEvaluationUtil.evaluateRule(
                    settings,
                    feature,
                    rule,
                    context,
                    evaluatedFeatureMap,
                    null,
                    storageService,
                    HashMap(),
                    serviceContainer,
                    getFlag = getFlag,
                    shouldSendImpressionToServer = shouldSendImpressionToServer,
                    impressionOwnerFeatureKey = impressionOwnerFeatureKey,
                )
                if ((preSegmentationResult["preSegmentationResult"] as Boolean?)!!) {
                    ruleToTestForTraffic = rule
                    break
                }
            }

            if (ruleToTestForTraffic != null) {
                val variation: Variation? = DecisionUtil().evaluateTrafficAndGetVariation(
                    settings,
                    ruleToTestForTraffic,
                    context,
                    serviceContainer
                )
                if (variation != null) {
                    val rollOutInformation: MutableMap<String, Any> = HashMap()
                    ruleToTestForTraffic.id?.let { rollOutInformation["rolloutId"] = it }
                    ruleToTestForTraffic.key?.let { rollOutInformation["rolloutKey"] = it }
                    variation.id?.let { rollOutInformation["rolloutVariationId"] = it }
                    evaluatedFeatureMap[featureKey] = rollOutInformation

                    return true
                }
            }

            // no rollout rule passed
            featureToSkip.add(featureKey)
            return false
        }

        // no rollout rule, evaluate experiments
        serviceContainer.getLoggerService()?.log(
            LogLevelEnum.INFO, "MEG_SKIP_ROLLOUT_EVALUATE_EXPERIMENTS",
            object : HashMap<String?, String?>() {
                init {
                    put("featureKey", featureKey)
                }
            })
        return true
    }

    /**
     * Retrieves eligible campaigns based on the provided campaign map and context.
     *
     * @param settings - The settings model.
     * @param campaignMap - A map containing feature keys and corresponding campaigns.
     * @param context - The context model.
     * @return An object containing eligible campaigns, campaigns with storage, and ineligible campaigns.
     */
    private fun getEligibleCampaigns(
        settings: Settings, campaignMap: Map<String, MutableList<Campaign>>,
        context: WingifyUserContext, storageService: StorageService,
        serviceContainer: ServiceContainer
    ): Map<String, Any> {
        val eligibleCampaigns: MutableList<Campaign> = ArrayList<Campaign>()
        val eligibleCampaignsWithStorage: MutableList<Campaign> = ArrayList<Campaign>()
        val inEligibleCampaigns: MutableList<Campaign> = ArrayList<Campaign>()

        for ((featureKey, campaigns) in campaignMap) {
            for (campaign in campaigns) {
                val storedDataMap: Map<String, Any>? =
                    StorageDecorator().getFeatureFromStorage(featureKey, context, storageService)
                try {

                    val storageMapAsString: String = mapper.writeValueAsString(
                        storedDataMap ?: emptyMap<String, Any>()
                    )
                    val storedData: Storage? =
                        mapper.readValue(
                            storageMapAsString,
                            Storage::class.java
                        )
                    if (storedData != null && storedData.isDecisionExpired()) {
                        serviceContainer.getLoggerService()?.log(
                            level = LogLevelEnum.WARN,
                            key = "MEG_FEATURE_DECISION_EXPIRED",
                            map = mapOf("featureKey" to featureKey, "id" to "${context.id}")
                        )
                    } else if (storedData?.experimentVariationId != null
                        && storedData.experimentVariationId.toString().isNotEmpty()
                    ) {

                        if (!storedData.experimentKey.isNullOrEmpty() && storedData.experimentKey == campaign.key) {
                            val variation: Variation? = CampaignUtil.getVariationFromCampaignKey(
                                settings,
                                storedData.experimentKey,
                                storedData.experimentVariationId!!
                            )
                            if (variation != null) {
                                serviceContainer.getLoggerService()?.log(
                                    LogLevelEnum.INFO,
                                    "MEG_CAMPAIGN_FOUND_IN_STORAGE",
                                    object : HashMap<String?, String?>() {
                                        init {
                                            put("campaignKey", storedData.experimentKey)
                                            put("userId", context.id)
                                        }
                                    })
                                if (eligibleCampaignsWithStorage.none { c -> c.key == campaign.key }) {
                                    eligibleCampaignsWithStorage.add(campaign)
                                }
                                continue
                            }
                        }
                    }
                } catch (e: Exception) {
                    throw RuntimeException(e)
                }
                // Check if user is eligible for the campaign
                if (CampaignDecisionService(serviceContainer).getPreSegmentationDecision(
                        campaign,
                        context
                    ) &&
                    CampaignDecisionService(serviceContainer).isUserPartOfCampaign(
                        context.id,
                        campaign,
                        context
                    )
                ) {
                    serviceContainer.getLoggerService()?.log(
                        LogLevelEnum.INFO,
                        "MEG_CAMPAIGN_ELIGIBLE",
                        object : HashMap<String?, String?>() {
                            init {
                                put(
                                    "campaignKey",
                                    if (campaign.type == CampaignTypeEnum.AB.value) campaign.key else campaign.name + "_" + campaign.ruleKey
                                )
                                put("userId", context.id)
                            }
                        })
                    eligibleCampaigns.add(campaign)
                    continue
                }

                inEligibleCampaigns.add(campaign)
            }
        }

        val result: MutableMap<String, Any> = HashMap()
        result["eligibleCampaigns"] = eligibleCampaigns
        result["eligibleCampaignsWithStorage"] = eligibleCampaignsWithStorage
        result["inEligibleCampaigns"] = inEligibleCampaigns

        return result
    }

    /**
     * Evaluates the eligible campaigns and determines the winner campaign.
     *
     * @param settings - The settings model.
     * @param featureKey - The key of the feature.
     * @param eligibleCampaigns - A list of eligible campaigns.
     * @param eligibleCampaignsWithStorage - A list of eligible campaigns with storage.
     * @param groupId - The ID of the group.
     * @param context - The context model.
     * @param storageService - The storage service.
     * @return The winner campaign.
     */
    private fun findWinnerCampaignAmongEligibleCampaigns(
        settings: Settings, featureKey: String?,
        eligibleCampaigns: List<Campaign>?,
        eligibleCampaignsWithStorage: List<Campaign>?,
        groupId: Int, context: WingifyUserContext, storageService: StorageService,
        serviceContainer: ServiceContainer
    ): Variation? {
        val campaignIds = CampaignUtil.getCampaignIdsFromFeatureKey(settings, featureKey)
        var winnerCampaign: Variation? = null
        try {
            val group = settings.groups!![groupId.toString()]
            val megAlgoNumber = if (group != null && !group.getEt().toString().isEmpty()
            ) group.getEt()!! else Constants.RANDOM_ALGO
            if (eligibleCampaignsWithStorage!!.size == 1) {
                try {
                    val campaignModel: String = mapper.writeValueAsString(
                        eligibleCampaignsWithStorage[0]
                    )
                    winnerCampaign =
                        mapper.readValue(campaignModel, Variation::class.java)
                } catch (e: JsonProcessingException) {
                    throw RuntimeException(e)
                }
                val finalWinnerCampaign: Variation? = winnerCampaign
                val map = mutableMapOf<String, String>().apply {
                    put(
                        "campaignKey",
                        (if (finalWinnerCampaign?.type.equals(CampaignTypeEnum.AB.value)) finalWinnerCampaign!!.key else finalWinnerCampaign!!.name + "_" + finalWinnerCampaign.ruleKey)!!
                    )
                    put("groupId", groupId.toString())
                    context.id?.let { put("userId", it) }
                }
                serviceContainer.getLoggerService()?.log(
                    LogLevelEnum.INFO,
                    "MEG_WINNER_CAMPAIGN",
                    map as Map<String?, String?>
                )
            } else if (eligibleCampaignsWithStorage.size > 1 && megAlgoNumber == Constants.RANDOM_ALGO) {
                winnerCampaign = normalizeWeightsAndFindWinningCampaign(
                    eligibleCampaignsWithStorage,
                    context,
                    campaignIds,
                    groupId,
                    storageService,
                    serviceContainer
                )
            } else if (eligibleCampaignsWithStorage.size > 1) {
                winnerCampaign = getCampaignUsingAdvancedAlgo(
                    settings,
                    eligibleCampaignsWithStorage,
                    context,
                    campaignIds,
                    groupId,
                    storageService,
                    serviceContainer
                )
            }

            if (eligibleCampaignsWithStorage.isEmpty()) {
                if (eligibleCampaigns!!.size == 1) {
                    try {
                        val campaignModel: String = mapper.writeValueAsString(
                            eligibleCampaigns[0]
                        )
                        winnerCampaign = mapper.readValue(
                            campaignModel,
                            Variation::class.java
                        )
                    } catch (e: JsonProcessingException) {
                        throw RuntimeException(e)
                    }
                    val finalWinnerCampaign1: Variation = winnerCampaign
                    serviceContainer.getLoggerService()?.log(
                        LogLevelEnum.INFO,
                        "MEG_WINNER_CAMPAIGN",
                        object : HashMap<String?, String?>() {
                            init {
                                put(
                                    "campaignKey",
                                    if (finalWinnerCampaign1.type.equals(CampaignTypeEnum.AB.value))
                                        finalWinnerCampaign1.key
                                    else
                                        finalWinnerCampaign1.name + "_" + finalWinnerCampaign1.ruleKey
                                )
                                put("groupId", groupId.toString())
                                put("userId", context.id)
                                put("algo", "")
                            }
                        })
                } else if (eligibleCampaigns.size > 1 && megAlgoNumber == Constants.RANDOM_ALGO) {
                    winnerCampaign = normalizeWeightsAndFindWinningCampaign(
                        eligibleCampaigns,
                        context,
                        campaignIds,
                        groupId,
                        storageService,
                        serviceContainer
                    )
                } else if (eligibleCampaigns.size > 1) {
                    winnerCampaign = getCampaignUsingAdvancedAlgo(
                        settings,
                        eligibleCampaigns,
                        context,
                        campaignIds,
                        groupId,
                        storageService,
                        serviceContainer
                    )
                }
            }
        } catch (exception: Exception) {
            serviceContainer.getLoggerService()?.log(
                LogLevelEnum.ERROR,
                "MEG: error inside findWinnerCampaignAmongEligibleCampaigns$exception"
            )
        }
        return winnerCampaign
    }

    /**
     * Normalizes the weights of shortlisted campaigns and determines the winning campaign using random allocation.
     *
     * @param shortlistedCampaigns - A list of shortlisted campaigns.
     * @param context - The context model.
     * @param calledCampaignIds - A list of campaign IDs that have been called.
     * @param groupId - The ID of the group.
     * @return The winning campaign or null if none is found.
     */
    private fun normalizeWeightsAndFindWinningCampaign(
        shortlistedCampaigns: List<Campaign>?,
        context: WingifyUserContext,
        calledCampaignIds: List<Int?>?,
        groupId: Int,
        storageService: StorageService,
        serviceContainer: ServiceContainer
    ): Variation? {
        try {
            // Clone so equal-weight assignment does not mutate shared Settings campaigns.
            val campaignClonesForEqualWeighting = shortlistedCampaigns?.mapNotNull { campaign ->
                try {
                    val campaignModel = mapper.writeValueAsString(campaign)
                    mapper.readValue(campaignModel, Campaign::class.java)
                } catch (e: JsonProcessingException) {
                    serviceContainer.getLoggerService()?.log(
                        level = LogLevelEnum.ERROR,
                        key = "MEG_CAMPAIGN_CLONE_FAILED",
                        map = mapOf(
                            "campaignKey" to "${campaign.key}",
                            "err" to "${e.message}"
                        )
                    )
                    null
                }
            } ?: emptyList()

            campaignClonesForEqualWeighting.forEach { campaign ->
                campaign.weight =
                    Math.round(Constants.MAX_TRAFFIC_PERCENT.toDouble() / campaignClonesForEqualWeighting.size) *
                        Constants.MAX_TRAFFIC_VALUE / Constants.MAX_TRAFFIC_VALUE.toDouble()
            }

            val variations: List<Variation> =
                campaignClonesForEqualWeighting.mapNotNull { campaign ->
                    try {
                        val campaignModel = mapper.writeValueAsString(campaign)
                        mapper.readValue(campaignModel, Variation::class.java)
                    } catch (e: JsonProcessingException) {
                        serviceContainer.getLoggerService()?.log(
                            level = LogLevelEnum.ERROR,
                            key = "MEG_CAMPAIGN_VARIATION_MAPPING_FAILED",
                            map = mapOf(
                                "campaignKey" to "${campaign.key}",
                                "err" to "${e.message}"
                            )
                        )
                        null
                    }
                }


            CampaignUtil.setCampaignAllocation(variations)
            // Use custom bucketing seed if enabled
            val bucketingId = BucketingIdResolver.resolve(
                context.id,
                context
            )
            val winnerVariation: Variation? =
                CampaignDecisionService(serviceContainer).getVariation(
                    variations,
                    DecisionMaker().calculateBucketValue(
                        getBucketingSeed(bucketingId, null, groupId)
                    )
                )

            if (winnerVariation != null) {
                serviceContainer.getLoggerService()?.log(
                    LogLevelEnum.INFO,
                    "MEG_WINNER_CAMPAIGN",
                    object : HashMap<String?, String?>() {
                        init {
                            put(
                                "campaignKey",
                                if (winnerVariation.type == CampaignTypeEnum.AB.value) winnerVariation.key else winnerVariation.name + "_" + winnerVariation.ruleKey
                            )
                            put("groupId", groupId.toString())
                            put("userId", context.id)
                            put("algo", "using random algorithm")
                        }
                    })

                val storageMap: MutableMap<String, Any> = java.util.HashMap()
                storageMap["featureKey"] = Constants.VWO_META_MEG_KEY + groupId
                storageMap["userId"] = context.id ?: 0
                storageMap["experimentId"] = winnerVariation.id ?: 0
                storageMap["experimentKey"] = winnerVariation.key ?: ""
                storageMap["experimentVariationId"] =
                    if (winnerVariation.type.equals(CampaignTypeEnum.PERSONALIZE.value)) winnerVariation.variations[0].id
                        ?: -1 else -1
                storageMap["context"] = context

                val cachedDecisionExpiryTime =
                    serviceContainer.getInitOptions().cachedDecisionExpiryTime
                if (cachedDecisionExpiryTime > 0) {
                    storageMap["decisionExpiryTime"] =
                        System.currentTimeMillis() + cachedDecisionExpiryTime
                }

                StorageDecorator().setDataInStorage(storageMap, storageService)

                if (calledCampaignIds!!.contains(winnerVariation.id)) {
                    return winnerVariation
                }
            } else {
                serviceContainer.getLoggerService()
                    ?.log(LogLevelEnum.INFO, "No winner campaign found for MEG group: $groupId")
            }
        } catch (exception: Exception) {
            serviceContainer.getLoggerService()?.log(
                LogLevelEnum.ERROR,
                "MEG: error inside normalizeWeightsAndFindWinningCampaign"
            )
        }
        return null
    }

    /**
     * Advanced algorithm to find the winning campaign based on priority order and weighted random distribution.
     *
     * @param settings - The settings model.
     * @param shortlistedCampaigns - A list of shortlisted campaigns.
     * @param context - The context model.
     * @param calledCampaignIds - A list of campaign IDs that have been called.
     * @param groupId - The ID of the group.
     * @param storageService - The storage service.
     * @return The winning campaign or null if none is found.
     */
    private fun getCampaignUsingAdvancedAlgo(
        settings: Settings,
        shortlistedCampaigns: List<Campaign>,
        context: WingifyUserContext,
        calledCampaignIds: List<Int?>,
        groupId: Int,
        storageService: StorageService,
        serviceContainer: ServiceContainer
    ): Variation? {
        var winnerCampaign: Variation? = null
        var found = false
        try {
            val group = settings.groups!![groupId.toString()]
            val priorityOrder: List<String>? = if (group != null && !group.p!!.isEmpty()
            ) group.p else java.util.ArrayList()
            val wt = if (group != null && !group.wt!!.isEmpty()
            ) group.wt else java.util.HashMap()
            for (integer in priorityOrder!!) {
                for (shortlistedCampaign in shortlistedCampaigns) {
                    if (shortlistedCampaign.id.toString() == integer) {
                        val campaignModel = mapper.writeValueAsString(
                            FunctionUtil.cloneObject(shortlistedCampaign)!!
                        )
                        winnerCampaign = mapper.readValue(
                            campaignModel,
                            Variation::class.java
                        )
                        found = true
                        break
                    } else if ((shortlistedCampaign.id.toString() + "_" + shortlistedCampaign.variations!![0].id) == integer) {
                        val campaignModel = mapper.writeValueAsString(
                            FunctionUtil.cloneObject(shortlistedCampaign)
                        )
                        winnerCampaign = mapper.readValue(
                            campaignModel,
                            Variation::class.java
                        )
                        found = true
                        break
                    }
                }
                if (found) break
            }

            if (winnerCampaign == null) {
                val participatingCampaignList: MutableList<Campaign?> = java.util.ArrayList()
                for (campaign in shortlistedCampaigns) {
                    val campaignId = campaign.id!!
                    if (wt!!.containsKey(campaignId.toString())) {
                        val clonedCampaign = FunctionUtil.cloneObject(campaign) as Campaign?
                        clonedCampaign!!.weight = wt!![campaignId.toString()]!!
                        participatingCampaignList.add(clonedCampaign)
                    } else if (wt!!.containsKey(campaignId.toString() + "_" + campaign.variations!![0].id)) {
                        val clonedCampaign = FunctionUtil.cloneObject(campaign) as Campaign?
                        clonedCampaign!!.weight =
                            wt!![campaignId.toString() + "_" + campaign.variations!![0].id]!!
                        participatingCampaignList.add(clonedCampaign)
                    }
                }

                val variations =
                    participatingCampaignList.filterNotNull().map { campaign: Campaign ->
                        try {
                            val campaignModel =
                                mapper.writeValueAsString(campaign)
                            return@map mapper.readValue<Variation>(
                                campaignModel,
                                Variation::class.java
                            )
                        } catch (e: JsonProcessingException) {
                            throw java.lang.RuntimeException(e)
                        }
                    }

                CampaignUtil.setCampaignAllocation(variations)
                // Use custom bucketing seed if enabled
                val bucketingId = BucketingIdResolver.resolve(
                    context.id,
                    context
                )
                winnerCampaign = CampaignDecisionService(serviceContainer).getVariation(
                    variations,
                    DecisionMaker().calculateBucketValue(
                        getBucketingSeed(
                            bucketingId,
                            null,
                            groupId
                        )
                    )
                )
            }

            val finalWinnerCampaign = winnerCampaign


            if (winnerCampaign != null) {
                serviceContainer.getLoggerService()?.log(
                    LogLevelEnum.INFO,
                    "MEG_WINNER_CAMPAIGN",
                    object : java.util.HashMap<String?, String?>() {
                        init {
                            put(
                                "campaignKey",
                                if (finalWinnerCampaign!!.type == CampaignTypeEnum.AB.value) finalWinnerCampaign!!.key else finalWinnerCampaign!!.name + "_" + finalWinnerCampaign!!.ruleKey
                            )
                            put("groupId", groupId.toString())
                            put("userId", context.id)
                            put("algo", "using advanced algorithm")
                        }
                    })

                val storageMap: MutableMap<String, Any> = java.util.HashMap()
                storageMap["featureKey"] = Constants.VWO_META_MEG_KEY + groupId
                storageMap["userId"] = context.id ?: 0
                storageMap["experimentId"] = winnerCampaign.id ?: 0
                storageMap["experimentKey"] = winnerCampaign.key ?: ""
                storageMap["experimentVariationId"] =
                    if (winnerCampaign.type == CampaignTypeEnum.PERSONALIZE.value) winnerCampaign.variations[0].id
                        ?: -1 else -1
                storageMap["context"] = context

                val cachedDecisionExpiryTime =
                    serviceContainer.getInitOptions().cachedDecisionExpiryTime
                if (cachedDecisionExpiryTime > 0) {
                    storageMap["decisionExpiryTime"] =
                        System.currentTimeMillis() + cachedDecisionExpiryTime
                }

                StorageDecorator().setDataInStorage(storageMap, storageService)

                if (calledCampaignIds.contains(winnerCampaign.id)) {
                    return winnerCampaign
                }
            } else {
                serviceContainer.getLoggerService()?.log(
                    LogLevelEnum.INFO,
                    "No winner campaign found for MEG group: $groupId"
                )
            }
        } catch (exception: java.lang.Exception) {
            serviceContainer.getLoggerService()?.log(
                LogLevelEnum.ERROR,
                "MEG: error inside getCampaignUsingAdvancedAlgo " + exception.message
            )
        }

        return null
    }

    /**
     * Converts the weight map to a map of integers.
     * @param wt - The weight map.
     * @return The converted map.
     */
    private fun convertWtToMap(wt: Map<String, Int>?): Map<Int, Int> {
        val wtToReturn: MutableMap<Int, Int> = HashMap()
        if (wt == null) return wtToReturn
        for ((key, value) in wt) {
            wtToReturn[key.toInt()] = value
        }
        return wtToReturn
    }
}

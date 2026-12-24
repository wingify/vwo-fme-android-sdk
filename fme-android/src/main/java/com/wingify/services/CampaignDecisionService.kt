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
import com.wingify.enums.CampaignTypeEnum
import com.wingify.models.Campaign
import com.wingify.models.Variation
import com.wingify.models.user.WingifyUserContext
import com.wingify.packages.decision_maker.DecisionMaker
import com.wingify.utils.BucketingIdResolver
import com.wingify.utils.EventsUtils

/**
 * Provides decision-making logic for campaigns.
 *
 * This class is responsible for determining which variation of a campaign should be displayed to a
 * user based on various factors, such as targeting rules and campaign configuration.
 */
class CampaignDecisionService(val serviceContainer: ServiceContainer) {

    /**
     * This method is used to check if the user is part of the campaign with custom bucketing support.
     * @param userId  User ID for which the check is to be performed.
     * @param campaign CampaignModel object containing the campaign settings.
     * @param context WingifyUserContext object for custom bucketing seed resolution.
     * @return  boolean value indicating if the user is part of the campaign.
     */
    fun isUserPartOfCampaign(
        userId: String?,
        campaign: Campaign?,
        context: WingifyUserContext?
    ): Boolean {

        if (campaign == null || userId == null) {
            return false
        }

        // Resolve bucketing ID using two-level safety check
        val bucketingId = BucketingIdResolver.resolve(
            userId,
            context
        ) ?: userId

        val trafficAllocation: Double
        // Check if the campaign is of type ROLLOUT or PERSONALIZE
        // If yes, set the traffic allocation to the weight of the first variation
        val campaignType = campaign.type
        val isRolloutOrPersonalize = campaignType == CampaignTypeEnum.ROLLOUT.value ||
                campaignType == CampaignTypeEnum.PERSONALIZE.value

        // Get salt and traffic allocation based on campaign type
        val variation = campaign.variations?.getOrNull(0)
        val salt = if (isRolloutOrPersonalize) variation?.salt else campaign.salt
        trafficAllocation = if (isRolloutOrPersonalize)
            variation?.weight!!
        else
            campaign.percentTraffic!!.toDouble()

        // Generate bucket key using salt if available, otherwise use campaign ID
        // Use bucketingId instead of userId for bucketing calculation
        val bucketKey = if (salt.isNullOrEmpty())
            campaign.id.toString() + "_" + bucketingId
        else
            salt + "_" + bucketingId

        val valueAssignedToUser = DecisionMaker().getBucketValueForUser(bucketKey)
        val isUserPart = valueAssignedToUser != 0 && valueAssignedToUser <= trafficAllocation

        // Format userId for logging - shows seed if custom bucketing is used
        val logUserId = BucketingIdResolver.formatUserIdForLogging(userId, bucketingId)

        LoggerService.infoLog(
            key = "USER_PART_OF_CAMPAIGN",
            data = mapOf(
                "userId" to logUserId,
                "campaignKey" to (campaign.ruleKey ?: ""),
                "notPart" to if (isUserPart) "" else "not"
            ),
            context = context,
            serviceContainer = serviceContainer
        )
        return isUserPart
    }

    /**
     * This method is used to get the variation for the user based on the bucket value.
     * @param variations  List of VariationModel objects containing the variations.
     * @param bucketValue  Bucket value assigned to the user.
     * @return  VariationModel object containing the variation for the user.
     */
    fun getVariation(variations: List<Variation>, bucketValue: Int): Variation? {
        for (variation in variations) {
            if (bucketValue >= variation.startRangeVariation && bucketValue <= variation.endRangeVariation) {
                return variation
            }
        }
        return null
    }

    /**
     * This method is used to check if the bucket value falls in the range of the variation.
     * @param variation  VariationModel object containing the variation settings.
     * @param bucketValue  Bucket value assigned to the user.
     * @return  VariationModel object containing the variation if the bucket value falls in the range, otherwise null.
     */
    fun checkInRange(variation: Variation, bucketValue: Int): Variation? {
        if (bucketValue >= variation.startRangeVariation && bucketValue <= variation.endRangeVariation) {
            return variation
        }
        return null
    }

    /**
     * This method is used to bucket the user to a variation based on the bucket value with custom bucketing support.
     * @param userId  User ID for which the bucketing is to be performed.
     * @param accountId  Account ID for which the bucketing is to be performed.
     * @param campaign  CampaignModel object containing the campaign settings.
     * @param context WingifyUserContext object for custom bucketing seed resolution.
     * @return  VariationModel object containing the variation allotted to the user.
     */
    fun bucketUserToVariation(
        userId: String?,
        accountId: String,
        campaign: Campaign?,
        context: WingifyUserContext?
    ): Variation? {

        if (campaign == null || userId == null) {
            return null
        }

        // Resolve bucketing ID using two-level safety check
        val bucketingId = BucketingIdResolver.resolve(
            userId,
            context
        ) ?: userId

        val multiplier = if (campaign.percentTraffic != 0) 1 else 0
        val percentTraffic = campaign.percentTraffic!!
        // get salt from campaign
        val salt = campaign.salt
        // if salt is not null and not empty, use salt else use campaign id
        // Use bucketingId instead of userId for bucketing calculation
        val bucketKey = if (salt.isNullOrEmpty()) {
            campaign.id.toString() + "_" + accountId + "_" + bucketingId
        } else {
            salt + "_" + accountId + "_" + bucketingId
        }
        val hashValue = DecisionMaker().generateHashValue(bucketKey)
        val bucketValue =
            DecisionMaker().generateBucketValue(hashValue, Constants.MAX_TRAFFIC_VALUE, multiplier)

        // Format userId for logging - shows seed if custom bucketing is used
        val logUserId = BucketingIdResolver.formatUserIdForLogging(userId, bucketingId)

        LoggerService.debugLog(
            key = "USER_BUCKET_TO_VARIATION",
            data = mapOf(
                "userId" to logUserId,
                "campaignKey" to (campaign.ruleKey ?: ""),
                "percentTraffic" to percentTraffic.toString(),
                "bucketValue" to bucketValue.toString(),
                "hashValue" to hashValue.toString()
            ),
            context = context,
            serviceContainer = serviceContainer
        )

        return getVariation(campaign.variations!!, bucketValue)
    }

    /**
     * This method is used to analyze the pre-segmentation decision for the user in the campaign.
     * @param campaign  CampaignModel object containing the campaign settings.
     * @param context  VWOContext object containing the user context.
     * @return  boolean value indicating if the user passes the pre-segmentation.
     */
    fun getPreSegmentationDecision(campaign: Campaign, context: WingifyUserContext): Boolean {
        val campaignType = campaign.type

        val segmentsEvents =
            if (campaignType == CampaignTypeEnum.ROLLOUT.value || campaignType == CampaignTypeEnum.PERSONALIZE.value) {
                campaign.variations!![0].segments_events
            } else if (campaignType == CampaignTypeEnum.AB.value) {
                campaign.segments_events
            } else {
                emptyList()
            }
        var segments: Map<String, Any>? = emptyMap()
        if (!segmentsEvents.isNullOrEmpty()) {
            segments = mapOf("cnds" to segmentsEvents)
        } else {
            segments =
                if (campaignType == CampaignTypeEnum.ROLLOUT.value || campaignType == CampaignTypeEnum.PERSONALIZE.value) {
                    campaign.variations!![0].segments
                } else if (campaignType == CampaignTypeEnum.AB.value) {
                    campaign.segments ?: emptyMap()
                } else {
                    emptyMap()
                }
        }
        val campaignKey = if (campaign.type == CampaignTypeEnum.AB.value) {
            campaign.key ?: ""
        } else {
            "${campaign.name.orEmpty()}_${campaign.ruleKey.orEmpty()}"
        }
        if (segments.isEmpty()) {
            LoggerService.infoLog(
                key = "SEGMENTATION_SKIP",
                data = mapOf(
                    "userId" to (context.id ?: ""),
                    "campaignKey" to campaignKey,
                ),
                context = context,
                serviceContainer = serviceContainer
            )
            return true
        } else {

            val preSegmentationResult = getPreSegmentationResult(campaign, context, segments)
            LoggerService.infoLog(
                key = "SEGMENTATION_STATUS",
                data = mapOf(
                    "userId" to (context.id ?: ""),
                    "campaignKey" to campaignKey,
                    "status" to if (preSegmentationResult) "passed" else "failed"
                ),
                context = context,
                serviceContainer = serviceContainer
            )
            return preSegmentationResult
        }
    }

    /**
     * Evaluates campaign pre-segmentation, using the events DSL when the campaign requires it.
     *
     * @param campaign Rule whose `isEventsDsl` selects the evaluator.
     * @param context User whose custom variables or events are tested.
     * @param segments Pre-segmentation DSL.
     * @return `true` when the user passes pre-segmentation.
     */
    private fun getPreSegmentationResult(
        campaign: Campaign,
        context: WingifyUserContext,
        segments: Map<String, Any>
    ): Boolean {
        val preSegmentationResult = if (campaign.isEventsDsl) {
            EventsUtils().getEventsPreSegmentation(segments, context, serviceContainer)
        } else {
            serviceContainer.getSegmentationManager().validateSegmentation(
                segments, context.customVariables
            )
        }
        return preSegmentationResult
    }

    /**
     * This method is used to get the variation allotted to the user in the campaign with custom bucketing support.
     * @param userId  User ID for which the variation is to be allotted.
     * @param accountId  Account ID for which the variation is to be allotted.
     * @param campaign  CampaignModel object containing the campaign settings.
     * @param context WingifyUserContext object for custom bucketing seed resolution.
     * @return  VariationModel object containing the variation allotted to the user.
     */
    fun getVariationAllotted(
        userId: String?,
        accountId: String,
        campaign: Campaign,
        context: WingifyUserContext?
    ): Variation? {
        val isUserPart = isUserPartOfCampaign(userId, campaign, context)
        return if (campaign.type == CampaignTypeEnum.ROLLOUT.value || campaign.type == CampaignTypeEnum.PERSONALIZE.value) {
            if (isUserPart) campaign.variations!![0] else null
        } else {
            if (isUserPart) bucketUserToVariation(userId, accountId, campaign, context) else null
        }
    }
}
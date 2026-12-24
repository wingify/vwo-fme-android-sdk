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
package com.wingify.api

import com.wingify.ServiceContainer
import com.wingify.WingifyClient
import com.wingify.constants.Constants
import com.wingify.constants.Constants.FEATURE_KEY
import com.wingify.decorators.StorageDecorator
import com.wingify.enums.ApiEnum
import com.wingify.enums.CampaignTypeEnum
import com.wingify.enums.DebuggerCategoryEnum
import com.wingify.models.Campaign
import com.wingify.models.Feature
import com.wingify.models.HoldoutGroup
import com.wingify.models.Settings
import com.wingify.models.Storage
import com.wingify.models.Variation
import com.wingify.models.impression.ImpressionPayload
import com.vwo.models.user.GetFlag
import com.wingify.models.user.WingifyUserContext
import com.wingify.packages.decision_maker.DecisionMaker
import com.vwo.packages.logger.enums.LogLevelEnum
import com.wingify.models.isFlagRetired
import com.wingify.services.HoldoutGroupService
import com.wingify.services.HooksManager
import com.wingify.services.LoggerService
import com.wingify.services.StorageService
import com.wingify.utils.CampaignUtil.getVariationFromCampaignKey
import com.wingify.utils.DecisionUtil
import com.wingify.utils.FunctionUtil.getAllExperimentRules
import com.wingify.utils.FunctionUtil.getFeatureFromKey
import com.wingify.utils.FunctionUtil.getSpecificRulesBasedOnType
import com.wingify.utils.ImpressionExposureHelper
import com.wingify.utils.UserTrackingUsageUtil
import com.wingify.utils.RuleEvaluationUtil
import com.wingify.utils.UUIDUtils
import com.wingify.utils.extractDecisionKeys
import com.wingify.utils.sendDebugEventToVWO
import com.wingify.utils.toMap
import org.json.JSONObject

object GetFlagAPI {

    /**
     * This method is used to get the flag value for the given feature key.
     * @param featureKey Feature key for which flag value is to be fetched.
     * @param settings Settings object containing the account settings.
     * @param context  VWOContext object containing the user context.
     * @param hookManager  HooksManager object containing the integrations.
     * @param shouldSendImpressionToServer When false, variationShown is stashed for [GetFlag.exposeResult].
     * @return GetFlag object containing the flag value.
     */
    fun getFlag(
        featureKey: String,
        settings: Settings,
        context: WingifyUserContext,
        serviceContainer: ServiceContainer,
        hookManager: HooksManager,
        shouldSendImpressionToServer: Boolean = true,
    ): GetFlag {
        return serviceContainer.withFlagLocksForEvaluation(settings, featureKey, context.id) {

            // Store the logs as higher order function and later invoke them when required
            // REASON:  it's a drop in replacement for execution flow change without any side-effects on
            //          the logical flow.
            val logsToBeShownAfterHoldoutLogs = mutableListOf<() -> Unit>()

            val impressionPayload = ImpressionPayload()

            val getFlag = GetFlag(context)
            var shouldCheckForExperimentsRules = false
            var variationShownEnqueued = false
            // When sticky storage has explicit variationShownSent=false, never auto-enqueue
            // even if the caller asked for shouldSend=true (requires exposeResult).
            var suppressAutoSendDueToPendingExpose = false

            val passedRulesInformation: MutableMap<String, Any> = HashMap()
            val evaluatedFeatureMap: MutableMap<String, Any> = HashMap()

            // True when the effective decision is served entirely from local storage (rollout-only path).
            // In that case the hook should only fire if shouldTriggerIntegrationCallbackAlways is set,
            // mirroring the behaviour of the stored-experiment and stored-holdout early-exit paths.
            var isDecisionFromStorage = false

            // get feature object from feature key
            val feature: Feature? = getFeatureFromKey(settings, featureKey)

            /**
             * Whether this evaluation should enqueue variationShown now.
             *
             * False when the caller passed `shouldSendImpressionToServer = false`, or when storage
             * has `variationShownSent = false` and the visitor must call [GetFlag.exposeResult].
             */
            fun effectiveShouldSend(): Boolean =
                shouldSendImpressionToServer && !suppressAutoSendDueToPendingExpose

            /**
             * Records variationShown impressions built during this evaluation.
             *
             * Enqueues [payload] now when `effectiveShouldSend` is true; otherwise merges it into
             * `getFlag`'s stash for [GetFlag.exposeResult]. Sets `variationShownEnqueued` only
             * when a non-empty payload is written to the batch DB.
             *
             * @param payload Impressions collected for this evaluation.
             * @return `true` when the payload was enqueued; `false` when it is empty, deferred, or the send failed.
             */
            fun recordImpressions(payload: ImpressionPayload): Boolean {
                val enqueued = ImpressionExposureHelper.record(
                    settings = settings,
                    impressionPayload = payload,
                    context = context,
                    serviceContainer = serviceContainer,
                    shouldSend = effectiveShouldSend(),
                    getFlag = getFlag,
                    featureKey = featureKey,
                    feature = feature,
                )
                if (enqueued) variationShownEnqueued = true
                return enqueued
            }

            /**
             * Attaches evaluation dependencies so a stored-decision early return can still
             * call [GetFlag.exposeResult]. [ImpressionExposureHelper.record] attaches them on the send path.
             */
            fun attachExposeDeps() {
                getFlag.attachExposeDeps(
                    ImpressionExposureHelper.ExposeDeps(
                        settings = settings,
                        featureKey = featureKey,
                        context = context,
                        serviceContainer = serviceContainer,
                        isEnabled = getFlag.isEnabled(),
                    )
                )
            }

            /**
             * Returns the flag after the monthly-active-user gate.
             *
             * Skips `vwo_feTrackUsage` when this call sent or stashed a variationShown, because
             * both events track the same user. An empty queue sends the usage event now, so a
             * getFlag that only drives the experience is still counted without waiting for
             * [GetFlag.exposeResult].
             *
             * @param variationShownSent Whether this path already enqueued variationShown.
             */
            fun returnWithUserTrackingGate(variationShownSent: Boolean): GetFlag {
                // A stashed impression was not dispatched, so it does not cover the user for
                // MAU billing. Only a real send (or this call's enqueue) counts.
                val coveredByVariationShown = variationShownSent
                    || getFlag.isImpressionAlreadySent()
                return UserTrackingUsageUtil.evaluateFlagAndTrackUsage(
                    settings = settings,
                    context = context,
                    featureKey = featureKey,
                    feature = feature,
                    serviceContainer = serviceContainer,
                    variationShownSent = coveredByVariationShown,
                    getFlag = getFlag,
                )
            }

            // Initialize debug event properties
            val debugEventProps = mutableMapOf<String, Any>(
                "an" to ApiEnum.GET_FLAG.value,
                "uuid" to context.getUuid(serviceContainer),
                FEATURE_KEY to featureKey,
                "sId" to context.sessionId
            )

            /**
             * Decision object to be sent for the integrations
             */
            val decision = mutableMapOf<String, Any>().apply {
                feature?.name?.let { put("featureName", it) }
                feature?.id?.let { put("featureId", it) }
                feature?.key?.let { put("featureKey", it) }
                context.id?.let { put(Constants.USER_ID, it) }
                put("api", ApiEnum.GET_FLAG.value)

                // default decisions for holdouts; fallback values
                put(Constants.KEY_DECISION_IS_USER_PART_OF_CAMPAIGN, false)
                put("isPartOfHoldout", false)
                put("holdoutIDs", emptyList<Int>())

                val isAnyHoldoutApplicableForThisFeature =
                    settings.holdoutGroups?.any { isHoldoutApplicableToFeature(it, feature?.id) }
                        ?: false

                put("isHoldoutPresent", isAnyHoldoutApplicableForThisFeature)
            }

            val storageService = StorageService(serviceContainer)
            val storedDataMap: Map<String, Any>? =
                StorageDecorator().getFeatureFromStorage(featureKey, context, storageService)

            /**
             * If feature is found in the storage, return the stored variation or holdout decision
             */

            var storedData: Storage? = null

            /**
             * Fetch must not clear a sent sticky on the same decision. A new assignment still stores
             * the current send intent. A legacy decision with no key counts as sent.
             */
            fun variationShownSentToStore(sameStickyDecision: Boolean): Boolean {
                if (effectiveShouldSend()) return true
                return sameStickyDecision && storedData?.isVariationShownAlreadySent() == true
            }

            try {
                val storageMapAsString: String = WingifyClient.objectMapper.writeValueAsString(
                    obj = storedDataMap?.toMap() ?: emptyMap<String, Any>()
                )
                storedData = WingifyClient.objectMapper.readValue(
                    json = storageMapAsString, clazz = Storage::class.java
                )

                val isInHoldout = storedData?.holdoutIds?.values.isNullOrEmpty().not()

                // locally saved "in holdout" ids and "not in holdout" ids
                val savedHoldoutIds = storedData?.holdoutIds?.values
                val savedNotInHoldoutIds = storedData?.notInHoldoutIds?.values

                val holdoutIdsFromSettings =
                    settings.holdoutGroups
                        ?.filter { isHoldoutApplicableToFeature(it, feature?.id) }
                        ?.mapNotNull { it.id } ?: listOf()

                val onServerButHidNotInLocal = holdoutIdsFromSettings.filter {
                    isOnServerButNotInLocal(it, savedHoldoutIds, savedNotInHoldoutIds)
                }

                //
                // get a list of
                // localHidAlsoValidOnServer - ids from local storage that are still on server ( valid ids )
                // _    - ids that are not on server {( meaning they have been removed from server)
                //                             (these needs to be removed because doesn't exist)}
                val localHidAlsoValidOnServer =
                    savedHoldoutIds?.filter { isIdPresentOnServer(it, holdoutIdsFromSettings) }
                        ?.toSet()
                        ?.toList() // remove if any duplicate ids
                        ?: listOf()

                // just like above, these ids were there on the server too
                val validSavedNotInHoldoutIds =
                    savedNotInHoldoutIds?.filter { isIdPresentOnServer(it, holdoutIdsFromSettings) }
                        ?.toSet()
                        ?.toList() // remove if any duplicate ids
                        ?: listOf()

                // Only treat stored "in holdout" as valid for this feature if the holdout still
                // applies to this feature (feature id still in holdout's featureIds, or holdout is global).
                // If the holdout was detached from this feature, we must not early-exit as "blocked by holdout".
                val holdoutIdsStillApplicableToThisFeature = settings.holdoutGroups
                    ?.filter { isHoldoutApplicableToFeature(it, feature?.id) }
                    ?.mapNotNull { it.id } ?: emptyList()
                val localHidAlsoValidOnServerForThisFeature =
                    localHidAlsoValidOnServer.filter {
                        isIdPresentOnServer(
                            it,
                            holdoutIdsStillApplicableToThisFeature
                        )
                    }

                if (isInHoldout && localHidAlsoValidOnServerForThisFeature.isNotEmpty()) {
                    LoggerService.infoLog(
                        key = "STORED_HOLDOUT_DECISION_FOUND",
                        data = mapOf(
                            Constants.USER_ID to (context.id ?: ""),
                            "featureKey" to featureKey,
                            "holdoutId" to localHidAlsoValidOnServerForThisFeature.toString()
                        ),
                        context = context,
                        serviceContainer = serviceContainer
                    )

                    var holdoutImpressions = ImpressionPayload()
                    // we might have new holdouts in server
                    // we need to evaluate them and send the data to the server
                    if (feature != null) {
                        if (storedData.variationShownSent == false) {
                            suppressAutoSendDueToPendingExpose = true
                            LoggerService.infoLog(
                                key = "CACHED_AWAITING_EXPOSE",
                                data = mapOf(
                                    Constants.USER_ID to (context.id ?: ""),
                                    "featureKey" to featureKey,
                                ),
                                context = context,
                                serviceContainer = serviceContainer
                            )
                        }

                        val holdoutGroupService =
                            HoldoutGroupService(DecisionMaker(), serviceContainer)
                        holdoutImpressions = holdoutGroupService.getHoldoutsFor(
                            settings = settings,
                            feature = feature,
                            context = context,
                            storageService = storageService
                        ).second

                        // filter out holdouts that were not part of the holdout
                        val (qualifiedIdsAfterEvaluation, notQualifiedIdsAfterEvaluation) = holdoutImpressions.impressionList.partition { it.variationId == Constants.Holdouts.VARIATION_IS_PART_OF_HOLDOUT }
                            .let { (qualified, notQualified) ->
                                qualified.map { it.campaignId } to notQualified.map { it.campaignId }
                            }

                        ImpressionExposureHelper.record(
                            settings = settings,
                            impressionPayload = holdoutImpressions,
                            context = context,
                            serviceContainer = serviceContainer,
                            shouldSend = effectiveShouldSend(),
                            getFlag = getFlag,
                            featureKey = featureKey,
                            feature = feature,
                        ).also { if (it) variationShownEnqueued = true }

                        // these are non duplicate final holdout ids that include
                        // local ids that still apply to this feature (valid for this feature only)
                        val finalInHoldoutIds =
                            (localHidAlsoValidOnServerForThisFeature + qualifiedIdsAfterEvaluation).toSet()
                                .toList()
                        val finalNotInHoldoutIds =
                            (notQualifiedIdsAfterEvaluation + validSavedNotInHoldoutIds).toSet()
                                .toList()

                        storageService.updateDataInStorage(
                            feature = feature, context = context, data = mapOf(
                                Constants.Holdouts.KEY_STORAGE_HOLDOUT_IDS to finalInHoldoutIds,
                                Constants.Holdouts.KEY_STORAGE_NOT_IN_HOLDOUT_IDS to finalNotInHoldoutIds,
                                Constants.KEY_VARIATION_SHOWN_SENT to variationShownSentToStore(
                                    sameStickyDecision = true,
                                ),
                            )
                        )
                    }

                    getFlag.setIsEnabled(false)
                    getFlag.setVariables(emptyList())

                    if (serviceContainer.getInitOptions().shouldTriggerIntegrationCallbackAlways) {
                        decision["isPartOfHoldout"] = true
                        decision["holdoutIDs"] = localHidAlsoValidOnServerForThisFeature
                        ensureDecisionDefaults(decision, context, settings)

                        hookManager.set(decision)
                        hookManager.execute(hookManager.get())
                    }

                    // Decision served from storage — sync persisted context vars with the latest
                    // values from `context` if they have diverged. No-op when they match.
                    syncContextVarsToStorageIfDiverged(
                        context = context,
                        storedDataMap = storedDataMap,
                        feature = feature,
                        storageService = storageService
                    )

                    attachExposeDeps()
                    return@withFlagLocksForEvaluation returnWithUserTrackingGate(variationShownEnqueued)
                } else {

                    // update local storage: only persist holdout ids that still apply to this feature,
                    // so if feature was detached from a holdout we clear it and re-evaluate next time
                    storageService.updateDataInStorage(
                        feature = feature, context = context, data = mapOf(
                            Constants.Holdouts.KEY_STORAGE_HOLDOUT_IDS to localHidAlsoValidOnServerForThisFeature,
                            Constants.Holdouts.KEY_STORAGE_NOT_IN_HOLDOUT_IDS to validSavedNotInHoldoutIds,
                        )
                    )

                }

                if (storedData.isDecisionExpiryTimeFoundInStorage() && storedData.isDecisionExpired()) {
                    serviceContainer.getLoggerService()?.log(
                        key = "DECISION_EXPIRED",
                        level = LogLevelEnum.WARN,
                        map = mapOf("featureKey" to featureKey, "id" to "${context.id}")
                    )
                } else if (storedData?.experimentVariationId?.toString()?.isNotEmpty() == true) {

                    if (storedData.experimentKey != null && storedData.experimentKey!!.isNotEmpty()) {
                        val variation: Variation? = getVariationFromCampaignKey(
                            settings, storedData.experimentKey, storedData.experimentVariationId!!
                        )
                        // If variation is found in settings, return the variation
                        if (variation != null) {
                            LoggerService.infoLog(
                                key = "STORED_VARIATION_FOUND",
                                data = mapOf(
                                    Constants.VARIATION_KEY to (variation.name ?: ""),
                                    Constants.USER_ID to (context.id ?: ""),
                                    Constants.KEY_EXPERIMENT_TYPE to "experiment",
                                    Constants.KEY_EXPERIMENT_KEY to (storedData.experimentKey ?: "")
                                ),
                                context = context,
                                serviceContainer = serviceContainer
                            )

                            getFlag.setIsEnabled(true)
                            decision[Constants.KEY_DECISION_IS_USER_PART_OF_CAMPAIGN] = true
                            getFlag.setVariables(variation.variables)
                            attachExposeDeps()

                            if (serviceContainer.getInitOptions().shouldTriggerIntegrationCallbackAlways) {
                                storedData.rolloutId?.let { decision["rolloutId"] = it }
                                storedData.rolloutKey?.let { decision["rolloutKey"] = it }
                                storedData.rolloutVariationId?.let {
                                    decision["rolloutVariationId"] = it
                                }
                                storedData.experimentId?.let { decision["experimentId"] = it }
                                storedData.experimentKey?.let {
                                    decision[Constants.KEY_EXPERIMENT_KEY] = it
                                }
                                storedData.experimentVariationId?.let {
                                    decision["experimentVariationId"] = it
                                }
                                ensureDecisionDefaults(decision, context, settings)

                                hookManager.set(decision)
                                hookManager.execute(hookManager.get())
                            }

                            // Decision served from storage — sync persisted context vars with the
                            // latest values from `context` if they have diverged. No-op when they match.
                            syncContextVarsToStorageIfDiverged(
                                context = context,
                                storedDataMap = storedDataMap,
                                feature = feature,
                                storageService = storageService
                            )

                            val awaitingExpose = storedData.variationShownSent == false
                            if (awaitingExpose) {
                                suppressAutoSendDueToPendingExpose = true
                                LoggerService.infoLog(
                                    key = "CACHED_AWAITING_EXPOSE",
                                    data = mapOf(
                                        Constants.USER_ID to (context.id ?: ""),
                                        "featureKey" to featureKey,
                                    ),
                                    context = context,
                                    serviceContainer = serviceContainer
                                )
                                // Still discover new holdouts, but never auto-send while awaiting expose.
                                sendNotInHoldoutForNewlyAddedHoldouts(
                                    newIds = onServerButHidNotInLocal,
                                    feature = feature,
                                    settings = settings,
                                    context = context,
                                    impressionPayload = impressionPayload,
                                    storageService = storageService,
                                    storedData = storedData,
                                    serviceContainer = serviceContainer,
                                )
                                if (impressionPayload.hasValidData()) {
                                    recordImpressions(impressionPayload)
                                }
                                return@withFlagLocksForEvaluation returnWithUserTrackingGate(false)
                            }

                            sendNotInHoldoutForNewlyAddedHoldouts(
                                newIds = onServerButHidNotInLocal,
                                feature = feature,
                                settings = settings,
                                context = context,
                                impressionPayload = impressionPayload,
                                storageService = storageService,
                                storedData = storedData,
                                serviceContainer = serviceContainer,
                            )
                            if (impressionPayload.hasValidData()) {
                                recordImpressions(impressionPayload)
                            }

                            // Legacy absent / explicit true → already sent; only new holdout hits may enqueue.
                            return@withFlagLocksForEvaluation returnWithUserTrackingGate(
                                if (impressionPayload.hasValidData()) variationShownEnqueued
                                else true,
                            )
                        }
                    }
                } else if (storedData?.rolloutKey != null && storedData.rolloutKey!!.isNotEmpty() && storedData.rolloutId != null && storedData.rolloutId.toString()
                        .isNotEmpty()
                ) {

                    val variation: Variation? = getVariationFromCampaignKey(
                        settings, storedData.rolloutKey, storedData.rolloutVariationId
                    )
                    // If variation is found in settings, evaluate experiment rules
                    if (variation != null) {
                        logsToBeShownAfterHoldoutLogs.add {
                            LoggerService.infoLog(
                                key = "STORED_VARIATION_FOUND",
                                data = mapOf(
                                    Constants.VARIATION_KEY to (variation.name ?: ""),
                                    Constants.USER_ID to (context.id ?: ""),
                                    Constants.KEY_EXPERIMENT_TYPE to "rollout",
                                    Constants.KEY_EXPERIMENT_KEY to (storedData.rolloutKey ?: ""),
                                ),
                                context = context,
                                serviceContainer = serviceContainer
                            )

                            LoggerService.debugLog(
                                key = "EXPERIMENTS_EVALUATION_WHEN_ROLLOUT_PASSED",
                                data = mapOf(Constants.USER_ID to (context.id ?: "")),
                                context = context,
                                serviceContainer = serviceContainer
                            )
                        }

                        // need to change here
                        sendNotInHoldoutForNewlyAddedHoldouts(
                            newIds = onServerButHidNotInLocal,
                            feature = feature,
                            settings = settings,
                            context = context,
                            impressionPayload = impressionPayload,
                            storageService = storageService,
                            storedData = storedData,
                            serviceContainer = serviceContainer,
                        )

                        getFlag.setIsEnabled(true)
                        decision[Constants.KEY_DECISION_IS_USER_PART_OF_CAMPAIGN] = true
                        getFlag.setVariables(variation.variables)
                        shouldCheckForExperimentsRules = true
                        isDecisionFromStorage = true
                        val featureInfo = mutableMapOf<String, Any>()
                        storedData.rolloutId?.let { featureInfo["rolloutId"] = it }
                        storedData.rolloutKey?.let { featureInfo["rolloutKey"] = it }
                        storedData.rolloutVariationId?.let {
                            featureInfo["rolloutVariationId"] = it
                        }
                        evaluatedFeatureMap[featureKey] = featureInfo

                        passedRulesInformation.putAll(featureInfo)

                        if (storedData.variationShownSent == false) {
                            suppressAutoSendDueToPendingExpose = true
                            LoggerService.infoLog(
                                key = "CACHED_AWAITING_EXPOSE",
                                data = mapOf(
                                    Constants.USER_ID to (context.id ?: ""),
                                    "featureKey" to featureKey,
                                ),
                                context = context,
                                serviceContainer = serviceContainer
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                serviceContainer.getLoggerService()?.log(
                    LogLevelEnum.ERROR,
                    "STORED_DATA_ERROR",
                    mapOf(Constants.ERR to e.toString()),
                )
            }

            /**
             * if feature is not found, return false
             */
            if (feature == null) {
                LoggerService.errorLog(
                    key = "FEATURE_NOT_FOUND",
                    data = mapOf("featureKey" to featureKey),
                    debugData = debugEventProps,
                    shouldSendToVWO = !settings.isFlagRetired(featureKey),
                    serviceContainer = serviceContainer
                )
                getFlag.setIsEnabled(false)

                if (serviceContainer.getInitOptions().shouldTriggerIntegrationCallbackAlways) {
                    ensureDecisionDefaults(decision, context, settings)

                    hookManager.set(decision)
                    hookManager.execute(hookManager.get())
                }

                return@withFlagLocksForEvaluation returnWithUserTrackingGate(false)
            }

            serviceContainer.getSegmentationManager()
                .setContextualData(settings, feature, context, serviceContainer)

            val holdoutGroup = mutableListOf<HoldoutGroup>()
            var holdoutImpressions = ImpressionPayload()

            // we want to only evaluate if getFlag is not true
            // meaning: nothing was found on local storage
            // only evaluate holdouts if we do not find anything in storage
            if (!getFlag.isEnabled()) {

                /**
                 * Check if user is in a holdout group for this feature
                 * If user is in holdout, exclude them from the feature and return
                 */
                val holdoutGroupService = HoldoutGroupService(DecisionMaker(), serviceContainer)
                holdoutGroupService.getHoldoutsFor(
                    settings = settings,
                    feature = feature,
                    context = context,
                    storageService = storageService
                ).apply {
                    holdoutGroup.clear()
                    holdoutGroup.addAll(elements = first)

                    holdoutImpressions = second
                }

                // merge impressions for holdout and get flag
                for (index in 0 until holdoutImpressions.size()) {
                    val hip = holdoutImpressions.get(index)
                    impressionPayload.add(
                        campaignId = hip.campaignId,
                        variationId = hip.variationId,
                        featureId = hip.featureId
                    )
                }

                if (holdoutGroup.isNotEmpty()) {

                    val qualifiedHoldoutNames = holdoutGroup.joinToString(
                        separator = ",", transform = { "${it.name}" })
                    val qualifiedHoldoutIds = holdoutGroup.mapNotNull { it.id }

                    decision["holdoutIDs"] = qualifiedHoldoutIds

                    LoggerService.infoLog(
                        key = "USER_IN_HOLDOUT_GROUP",
                        data = mapOf(
                            Constants.USER_ID to "${context.id}",
                            "featureId" to "${feature.id}",
                            "featureKey" to featureKey,
                            "holdoutGroupName" to qualifiedHoldoutNames
                        ),
                        context = context,
                        serviceContainer = serviceContainer
                    )

                    val holdoutStorageMap = mutableMapOf<String, Any>()
                    feature.key?.let { holdoutStorageMap["featureKey"] = it }
                    context.id?.let { holdoutStorageMap[Constants.USER_ID] = it }
                    holdoutStorageMap["context"] = context
                    holdoutStorageMap[Constants.KEY_STORAGE_CUSTOM_VARIABLES] =
                        context.customVariables
                    holdoutStorageMap[Constants.KEY_STORAGE_VARIATION_TARGETING_VARIABLES] =
                        context.variationTargetingVariables

                    val holdoutGroupSet = holdoutGroup.toSet()
                    holdoutStorageMap[Constants.Holdouts.KEY_STORAGE_HOLDOUT_IDS] =
                        holdoutGroup.map { it.id }
                    holdoutStorageMap[Constants.Holdouts.KEY_STORAGE_NOT_IN_HOLDOUT_IDS] =
                        settings.holdoutGroups
                            // only not selected ids
                            ?.filter { it !in holdoutGroupSet }
                            // applicable for global or targeted to specific feature id
                            ?.filter {
                                val isForThisFeature =
                                    (it.featureIds?.contains((feature.id ?: -1)) == true)
                                (it.isGlobal == true) || isForThisFeature
                            }
                            // store only ids as list
                            ?.map { it.id } ?: listOf<String>()
                    StorageDecorator().setDataInStorage(holdoutStorageMap, storageService)

                    getFlag.setIsEnabled(false)
                    getFlag.setVariables(emptyList())

                    LoggerService.infoLog(
                        key = "USER_EXCLUDED_DUE_TO_HOLDOUT",
                        data = mapOf(
                            Constants.USER_ID to "${context.id}",
                            "featureKey" to featureKey,
                            "holdoutId" to qualifiedHoldoutIds.joinToString(
                                prefix = "[",
                                postfix = "]",
                                transform = { "$it" })
                        ),
                        context = context,
                        serviceContainer = serviceContainer
                    )

                    decision["isEnabled"] = false
                    decision["isPartOfHoldout"] = true

                    // Persist send intent for holdout sticky decision.
                    storageService.updateDataInStorage(
                        feature = feature,
                        context = context,
                        data = mapOf(Constants.KEY_VARIATION_SHOWN_SENT to effectiveShouldSend()),
                    )

                    recordImpressions(impressionPayload)

                    ensureDecisionDefaults(decision, context, settings)
                    hookManager.set(decision)
                    hookManager.execute(hookManager.get())

                    return@withFlagLocksForEvaluation returnWithUserTrackingGate(variationShownEnqueued)
                } else {
                    LoggerService.infoLog(
                        key = "USER_NOT_EXCLUDED_DUE_TO_HOLDOUT",
                        data = mapOf(
                            Constants.USER_ID to "${context.id}",
                            "featureKey" to featureKey
                        ),
                        context = context,
                        serviceContainer = serviceContainer
                    )
                }
            }

            /**
             * get all the rollout rules for the feature and evaluate them
             * if any of the rollout rule passes, break the loop and evaluate the traffic
             */
            val rollOutRules: List<Campaign> =
                getSpecificRulesBasedOnType(feature, CampaignTypeEnum.ROLLOUT)
            if (rollOutRules.isNotEmpty() && !getFlag.isEnabled()) {
                val rolloutRulesToEvaluate: MutableList<Campaign> = ArrayList<Campaign>()
                for (rule in rollOutRules) {
                    val evaluateRuleResult: Map<String, Any> = RuleEvaluationUtil.evaluateRule(
                        settings,
                        feature,
                        rule,
                        context,
                        evaluatedFeatureMap,
                        HashMap(),
                        storageService,
                        decision,
                        serviceContainer,
                        getFlag,
                        effectiveShouldSend(),
                    )
                    val isForceUserApplicable =
                        evaluateRuleResult[Constants.KEY_FORCED_USER_CHECK] as Boolean
                    // Combined eligibility from force lists, MEG, and targeting segments.
                    // Force On/Off take precedence: Off fails this check and skips the rule;
                    // On (whitelistedObject) applies the variation and skips traffic.
                    // Flow is as per PRD
                    if (isForceUserApplicable) {
                        val whitelistedObject: Variation? =
                            evaluateRuleResult["whitelistedObject"] as? Variation
                        if (whitelistedObject != null) {
                            // Force On: apply rollout experience and skip traffic
                            getFlag.setIsEnabled(true)
                            getFlag.setVariables(whitelistedObject.variables)
                            shouldCheckForExperimentsRules = true
                            val featureMap: MutableMap<String, Any> = HashMap()
                            rule.id?.let { featureMap["rolloutId"] = it }
                            rule.key?.let { featureMap["rolloutKey"] = it }
                            whitelistedObject.id?.let { featureMap["rolloutVariationId"] = it }
                            evaluatedFeatureMap[featureKey] = featureMap
                            updateIntegrationsDecisionObject(
                                rule, whitelistedObject, passedRulesInformation, decision
                            )
                            break
                        }

                        rolloutRulesToEvaluate.add(rule)
                        val featureMap: MutableMap<String, Any> = HashMap()

                        rule.id?.let { featureMap["rolloutId"] = it }
                        rule.key?.let { featureMap["rolloutKey"] = it }
                        rule.variations?.getOrNull(0)?.id?.let {
                            featureMap["rolloutVariationId"] = it
                        }

                        evaluatedFeatureMap[featureKey] = featureMap
                        break
                    }
                }

                // Evaluate the passed rollout rule traffic and get the variation
                if (rolloutRulesToEvaluate.isNotEmpty()) {
                    val passedRolloutCampaign: Campaign = rolloutRulesToEvaluate[0]
                    val variation: Variation? =
                        DecisionUtil().evaluateTrafficAndGetVariation(
                            settings,
                            passedRolloutCampaign,
                            context,
                            serviceContainer
                        )
                    if (variation != null) {
                        getFlag.setIsEnabled(true)
                        decision[Constants.KEY_DECISION_IS_USER_PART_OF_CAMPAIGN] = true
                        getFlag.setVariables(variation.variables)
                        shouldCheckForExperimentsRules = true
                        updateIntegrationsDecisionObject(
                            passedRolloutCampaign, variation, passedRulesInformation, decision
                        )

                        impressionPayload.add(
                            campaignId = (passedRolloutCampaign.id ?: 0),
                            variationId = (variation.id ?: 0),
                            featureId = feature.id ?: Constants.IMPRESSION_NO_FEATURE_ID
                        )
                    }
                }
            } else {
                if (rollOutRules.isEmpty()) {
                    LoggerService.debugLog(
                        key = "EXPERIMENTS_EVALUATION_WHEN_NO_ROLLOUT_PRESENT",
                        context = context,
                        serviceContainer = serviceContainer
                    )
                }
                shouldCheckForExperimentsRules = true
            }

            /**
             * If any rollout rule passed pre segmentation and traffic evaluation, check for experiment rules
             * If no rollout rule passed, return false
             */
            if (shouldCheckForExperimentsRules) {
                val experimentRulesToEvaluate: MutableList<Campaign> = ArrayList<Campaign>()
                val experimentRules: List<Campaign> = getAllExperimentRules(feature)
                val megGroupWinnerCampaigns = mutableMapOf<Int, String>()

                for (rule in experimentRules) {
                    // Evaluate the rule here
                    val evaluateRuleResult: Map<String, Any> = RuleEvaluationUtil.evaluateRule(
                        settings,
                        feature,
                        rule,
                        context,
                        evaluatedFeatureMap,
                        megGroupWinnerCampaigns,
                        storageService,
                        decision,
                        serviceContainer,
                        getFlag,
                        effectiveShouldSend(),
                    )
                    val preSegmentationResult =
                        evaluateRuleResult["preSegmentationResult"] as Boolean
                    // If pre-segmentation passes, check if the rule has whitelisted variation or not
                    if (preSegmentationResult) {
                        val whitelistedObject: Variation? =
                            evaluateRuleResult["whitelistedObject"] as Variation?
                        // If whitelisted object is null, add the rule to the list of rules to evaluate
                        if (whitelistedObject == null) {
                            experimentRulesToEvaluate.add(rule)
                        } else {
                            // If whitelisted object is not null, update the decision object and send an impression
                            getFlag.setIsEnabled(true)
                            decision[Constants.KEY_DECISION_IS_USER_PART_OF_CAMPAIGN] = true
                            getFlag.setVariables(whitelistedObject.variables)
                            rule.id?.let { passedRulesInformation["experimentId"] = it }
                            rule.key?.let {
                                passedRulesInformation[Constants.KEY_EXPERIMENT_KEY] = it
                            }
                            whitelistedObject.id?.let {
                                passedRulesInformation["experimentVariationId"] = it
                            }
                        }
                        break
                    }
                }

                // Evaluate the passed experiment rule traffic and get the variation
                if (experimentRulesToEvaluate.isNotEmpty()) {
                    val campaign: Campaign = experimentRulesToEvaluate[0]
                    val variation: Variation? =
                        DecisionUtil().evaluateTrafficAndGetVariation(
                            settings,
                            campaign,
                            context,
                            serviceContainer
                        )
                    if (variation != null) {
                        getFlag.setIsEnabled(true)
                        decision[Constants.KEY_DECISION_IS_USER_PART_OF_CAMPAIGN] = true
                        getFlag.setVariables(variation.variables)
                        updateIntegrationsDecisionObject(
                            campaign, variation, passedRulesInformation, decision
                        )
                        impressionPayload.add(
                            campaignId = (campaign.id ?: 0),
                            variationId = (variation.id ?: 0),
                            featureId = feature.id ?: Constants.IMPRESSION_NO_FEATURE_ID
                        )
                        // A fresh experiment assignment was made on top of the stored rollout,
                        // so this is a new decision — the hook must fire unconditionally.
                        isDecisionFromStorage = false
                    } else {
                    }
                }
            }

            val storageMap = mutableMapOf<String, Any>()

            feature.key?.let { storageMap["featureKey"] = it }
            context.id?.let { storageMap[Constants.USER_ID] = it }

            val holdoutGroupSet = holdoutGroup.toSet()
            if (getFlag.isEnabled()) {
                storageMap["context"] = context
                // Persist current user-context variables alongside the decision so the next
                // call can detect drift and re-sync storage if the caller passes new values.
                storageMap[Constants.KEY_STORAGE_CUSTOM_VARIABLES] = context.customVariables
                storageMap[Constants.KEY_STORAGE_VARIATION_TARGETING_VARIABLES] =
                    context.variationTargetingVariables
                storageMap.putAll(passedRulesInformation)

                val cachedDecisionExpiryTime =
                    serviceContainer.getInitOptions().cachedDecisionExpiryTime
                if (cachedDecisionExpiryTime > 0) {

                    // Decision expiry: only set when we made a fresh decision (re-evaluated).
                    // - When stored decision is valid and not expired (isAlreadyValid): we reuse it and do
                    //   not add decisionExpiryTime to the write, so we don't overwrite/rewrite the TTL.
                    // - When stored is null or expired (!isAlreadyValid): we re-evaluated, so set new
                    //   expiry (now + cachedDecisionExpiryTime).

                    val decisionHasNotExpired = (storedData?.isDecisionExpired() != true)
                    val decisionExpiryTimeFoundInStorage =
                        (storedData?.isDecisionExpiryTimeFoundInStorage() == true)

                    val isDecisionValid =
                        (decisionExpiryTimeFoundInStorage && decisionHasNotExpired)

                    if (!isDecisionValid) {
                        val expiresAt = System.currentTimeMillis() + cachedDecisionExpiryTime
                        storageMap["decisionExpiryTime"] = expiresAt
                    } else {
                        storageMap["decisionExpiryTime"] = storedData?.decisionExpiryTime ?: 0
                    }
                }
            }

            // Written for disabled flags too: holdout bookkeeping and the deferred send intent
            // must survive process death so exposeResult can rebuild the decision from storage.
            storageMap[Constants.Holdouts.KEY_STORAGE_NOT_IN_HOLDOUT_IDS] =
                settings.holdoutGroups
                    // only not selected ids
                    ?.filter { it !in holdoutGroupSet }
                    // applicable for global or targeted to specific feature id
                    ?.filter {
                        val isForThisFeature =
                            (it.featureIds?.contains((feature.id ?: -1)) == true)
                        (it.isGlobal == true) || isForThisFeature
                    }
                    // store only ids as list
                    ?.map { it.id } ?: listOf<String>()

            // Same sticky decision keeps an already-sent flag. A new assignment stores the
            // current send intent (false when this call is fetchFlags).
            storageMap[Constants.KEY_VARIATION_SHOWN_SENT] = variationShownSentToStore(
                sameStickyDecision = isDecisionFromStorage,
            )

            StorageDecorator().setDataInStorage(storageMap, storageService)

            // Execute the integrations.
            // - Fresh decision (first launch, re-evaluation): always fire.
            // - Stored-rollout-only decision (subsequent launches): only fire when
            //   shouldTriggerIntegrationCallbackAlways is true, matching the behaviour of
            //   the stored-experiment and stored-holdout early-exit paths.
            if (!isDecisionFromStorage) {
                ensureDecisionDefaults(decision, context, settings)
                hookManager.set(decision)
                hookManager.execute(hookManager.get())
            } else if (serviceContainer.getInitOptions().shouldTriggerIntegrationCallbackAlways) {
                storedData?.rolloutId?.let { decision["rolloutId"] = it }
                storedData?.rolloutKey?.let { decision["rolloutKey"] = it }
                storedData?.rolloutVariationId?.let { decision["rolloutVariationId"] = it }
                ensureDecisionDefaults(decision, context, settings)
                hookManager.set(decision)
                hookManager.execute(hookManager.get())
            }

            // send debug event, if debugger is enabled
            if (feature.isDebuggerEnabled) {
                debugEventProps["cg"] = DebuggerCategoryEnum.DECISION.key
                debugEventProps["lt"] = com.wingify.enums.LogLevelEnum.INFO.name
                debugEventProps["msg_t"] = Constants.FLAG_DECISION_GIVEN
                debugEventProps["uuid"] = context.getUuid(serviceContainer)
                // Update debug event props with decision keys
                updateDebugEventProps(debugEventProps, decision)
                sendDebugEventToVWO(debugEventProps, serviceContainer)
            }

            /**
             * If the feature has an impact campaign, send an impression for the variation shown
             * If flag enabled - variation 2, else - variation 1
             */
            if (feature.impactCampaign.campaignId != null && feature.impactCampaign.campaignId.toString()
                    .isNotEmpty()
            ) {
                LoggerService.infoLog(
                    key = "IMPACT_ANALYSIS",
                    data = mapOf(
                        Constants.USER_ID to (context.id ?: ""),
                        "featureKey" to featureKey,
                        "status" to if (getFlag.isEnabled()) "enabled" else "disabled"
                    ),
                    context = context,
                    serviceContainer = serviceContainer
                )
                feature.impactCampaign.campaignId?.let {
                    impressionPayload.add(
                        campaignId = it,
                        variationId = (if (getFlag.isEnabled()) 2 else 1),
                        featureId = feature.id ?: Constants.IMPRESSION_NO_FEATURE_ID
                    )
                }
            }

            if (logsToBeShownAfterHoldoutLogs.isNotEmpty()) logsToBeShownAfterHoldoutLogs.forEach { it.invoke() }

            recordImpressions(impressionPayload)
            return@withFlagLocksForEvaluation returnWithUserTrackingGate(variationShownEnqueued)
        }
    }

    /**
     * Queues not-in-holdout impressions for holdout ids that are on the server but were
     * not present in local storage, then persists the updated not-in-holdout id list.
     *
     * @param settings Account settings for the impression.
     * @param context User context for the evaluation.
     * @param feature Feature being evaluated, or null.
     * @param newIds Holdout ids newly seen as not-in-holdout.
     * @param impressionPayload Payload collection to append impressions to.
     * @param storageService Storage used to persist the updated id list.
     * @param storedData Previously stored decision, or null.
     * @param serviceContainer SDK service container for uploads.
     * @param shouldUploadImmediately true to POST impressions now instead of batching.
     */
    private fun sendNotInHoldoutForNewlyAddedHoldouts(
        settings: Settings,
        context: WingifyUserContext,
        feature: Feature?,
        newIds: List<Int?>,
        impressionPayload: ImpressionPayload,
        storageService: StorageService,
        storedData: Storage?,
        serviceContainer: ServiceContainer,
    ) {

        val validNewIds = newIds.filterNotNull()
        if (validNewIds.isEmpty()) return

        validNewIds.forEach { hid ->
            impressionPayload.add(
                campaignId = hid,
                featureId = feature?.id ?: Constants.IMPRESSION_NO_FEATURE_ID,
                variationId = Constants.Holdouts.VARIATION_NOT_PART_OF_HOLDOUT
            )
        }

        val updatedIds = storedData?.notInHoldoutIds?.values?.toMutableSet() ?: mutableSetOf()
        updatedIds.addAll(validNewIds)

        storageService.updateDataInStorage(
            feature = feature, context = context, data = mapOf(
                Constants.Holdouts.KEY_STORAGE_NOT_IN_HOLDOUT_IDS to updatedIds.toList()
            )
        )
    }

    /**
     * This method is used to update the integrations decision object with the campaign and variation details.
     * @param campaign  CampaignModel object containing the campaign details.
     * @param variation  VariationModel object containing the variation details.
     * @param passedRulesInformation  Map containing the information of the passed rules.
     * @param decision  Map containing the decision object.
     */
    private fun updateIntegrationsDecisionObject(
        campaign: Campaign,
        variation: Variation,
        passedRulesInformation: MutableMap<String, Any>,
        decision: MutableMap<String, Any>
    ) {
        if (campaign.type == CampaignTypeEnum.ROLLOUT.value) {
            passedRulesInformation["rolloutId"] = campaign.id ?: 0
            passedRulesInformation["rolloutKey"] = campaign.key ?: ""
            passedRulesInformation["rolloutVariationId"] = variation.id ?: 0
        } else {
            passedRulesInformation["experimentId"] = campaign.id ?: 0
            passedRulesInformation[Constants.KEY_EXPERIMENT_KEY] = campaign.key ?: ""
            passedRulesInformation["experimentVariationId"] = variation.id ?: 0
        }
        decision.putAll(passedRulesInformation)
    }

    /**
     * Backfills the decision map with default values for keys that are normally populated during
     * a full evaluation (rollout/experiment rule processing + pre-segmentation) but may be absent
     * on early-exit code paths (stored holdout, stored variation, feature not found, live holdout).
     *
     * Also injects `_vwoUserId` into `customVariables` and (for AB/experiment) into
     * `variationTargetingVariables`, matching [DecisionUtil] so storage-hit integration callbacks
     * have the same shape as fresh evaluations.
     *
     * This keeps the integration hook payload shape consistent regardless of which code path
     * produced the decision, so callback consumers can rely on a fixed set of keys.
     *
     * @param decision Integration decision map to backfill.
     * @param context User context for `_vwoUserId` injection.
     * @param settings Account settings used to resolve campaign and UUID.
     */
    private fun ensureDecisionDefaults(
        decision: MutableMap<String, Any>,
        context: WingifyUserContext,
        settings: Settings
    ) {
        val (campaign, vwoUserId) = resolveCampaignAndVwoUserId(decision, context, settings)
        enrichDecisionContextVariables(decision, context, campaign, vwoUserId)

        decision.getOrPut("rolloutId") { "" }
        decision.getOrPut("rolloutKey") { "" }
        decision.getOrPut("rolloutVariationId") { "" }
        decision.getOrPut("experimentId") { "" }
        decision.getOrPut(Constants.KEY_EXPERIMENT_KEY) { "" }
        decision.getOrPut("experimentVariationId") { "" }
    }

    /**
     * Injects `_vwoUserId` into `customVariables` (always) and into
     * `variationTargetingVariables` for AB/experiment decisions, matching [DecisionUtil].
     *
     * @param decision Integration decision map to update.
     * @param context User context used when stored maps are missing.
     * @param campaign Resolved campaign, or null when unknown.
     * @param vwoUserId Value to inject as `_vwoUserId`, or null to skip.
     */
    private fun enrichDecisionContextVariables(
        decision: MutableMap<String, Any>,
        context: WingifyUserContext,
        campaign: Campaign?,
        vwoUserId: String?
    ) {
        @Suppress("UNCHECKED_CAST")
        val existingCustom =
            decision[Constants.KEY_STORAGE_CUSTOM_VARIABLES] as? Map<String, Any>
        val customVars = HashMap(existingCustom ?: context.customVariables)
        vwoUserId?.let { customVars["_vwoUserId"] = it }
        decision[Constants.KEY_STORAGE_CUSTOM_VARIABLES] = customVars

        @Suppress("UNCHECKED_CAST")
        val existingVtv =
            decision[Constants.KEY_STORAGE_VARIATION_TARGETING_VARIABLES] as? Map<String, Any>
        val targetingVars = HashMap(existingVtv ?: context.variationTargetingVariables)
        val isAbCampaign = campaign?.type == CampaignTypeEnum.AB.value
                || (decision["experimentId"] != null && decision["experimentId"] != "")
                || (decision[Constants.KEY_EXPERIMENT_KEY] as? String)?.isNotEmpty() == true
        if (isAbCampaign) {
            vwoUserId?.let { targetingVars["_vwoUserId"] = it }
        }
        decision[Constants.KEY_STORAGE_VARIATION_TARGETING_VARIABLES] = targetingVars
    }

    /**
     * Resolves the campaign referenced by [decision] (experiment key preferred, else rollout key)
     * and the `_vwoUserId` value to inject into integration payload maps — matching
     * [DecisionUtil] (`UUID` when [Campaign.isUserListEnabled], otherwise [WingifyUserContext.id]).
     *
     * @param decision Integration decision map that may contain experiment or rollout keys.
     * @param context User context for id / UUID.
     * @param settings Account settings used to look up the campaign.
     * @return Pair of resolved campaign (nullable) and `_vwoUserId` (nullable).
     */
    private fun resolveCampaignAndVwoUserId(
        decision: Map<String, Any>,
        context: WingifyUserContext,
        settings: Settings
    ): Pair<Campaign?, String?> {
        val campaignKey =
            (decision[Constants.KEY_EXPERIMENT_KEY] as? String)?.takeIf { it.isNotEmpty() }
                ?: (decision["rolloutKey"] as? String)?.takeIf { it.isNotEmpty() }
        val campaign = settings.campaigns?.firstOrNull { it.key == campaignKey }

        val vwoUserId = if (campaign?.isUserListEnabled == true) {
            UUIDUtils.getUUID(context.id, settings.accountId.toString())
        } else {
            context.id
        }
        return campaign to vwoUserId
    }

    /**
     * Sync the persisted `customVariables` / `variationTargetingVariables` with the values on
     * the currently-passed [context], writing only when storage has diverged. Decision-side
     * usage of these values is the responsibility of the caller (the integration hook payload
     * is backfilled from `context` via [ensureDecisionDefaults]).
     *
     * Storage is the snapshot, [context] is the source of truth — call this *after* the decision
     * has been served so the next read sees the latest caller-supplied context.
     *
     * No-op when the keys were never persisted (legacy storage before these keys on first storage)
     * or when stored and current values match.
     *
     * @param context Current caller context (source of truth).
     * @param storedDataMap Persisted storage map from the last evaluation, or null.
     * @param feature Feature being evaluated, or null.
     * @param storageService Storage used to write the update.
     */
    private fun syncContextVarsToStorageIfDiverged(
        context: WingifyUserContext,
        storedDataMap: Map<String, Any>?,
        feature: Feature?,
        storageService: StorageService
    ) {
        val storedCustomVariables =
            readContextMapFromStorage(storedDataMap, Constants.KEY_STORAGE_CUSTOM_VARIABLES)
        val storedVariationTargetingVariables = readContextMapFromStorage(
            storedDataMap,
            Constants.KEY_STORAGE_VARIATION_TARGETING_VARIABLES
        )

        // Treat absent stored values as "nothing to sync" — the canonical decision write
        // populates them on first storage. Only an existing stored value that *diverges* from
        // the currently-passed one triggers an update.
        val customVariablesDiverged = storedCustomVariables != null &&
                storedCustomVariables != context.customVariables
        val variationTargetingVariablesDiverged = storedVariationTargetingVariables != null &&
                storedVariationTargetingVariables != context.variationTargetingVariables

        if (!customVariablesDiverged && !variationTargetingVariablesDiverged) return

        val updateData = mutableMapOf<String, Any>()
        if (customVariablesDiverged) {
            updateData[Constants.KEY_STORAGE_CUSTOM_VARIABLES] = context.customVariables
        }
        if (variationTargetingVariablesDiverged) {
            updateData[Constants.KEY_STORAGE_VARIATION_TARGETING_VARIABLES] =
                context.variationTargetingVariables
        }
        storageService.updateDataInStorage(
            feature = feature,
            context = context,
            data = updateData
        )
    }

    /**
     * Reads a persisted context-vars map from [data], handling both the [JSONObject]
     * representation (returned by [MobileDefaultStorage.get] before [toMap]) and a
     * plain [Map] (in case a custom storage connector returns one directly).
     *
     * Returns `null` when the key is absent so callers can distinguish "never persisted" from
     * "persisted as empty map".
     *
     * @param data Persisted storage map, or null.
     * @param key Storage key for custom or variation-targeting variables.
     * @return Parsed map, or null when the key is missing or not a map.
     */
    private fun readContextMapFromStorage(
        data: Map<String, Any>?,
        key: String
    ): Map<String, Any>? {
        val raw = data?.get(key) ?: return null
        return when (raw) {
            is JSONObject -> raw.toMap()
            is Map<*, *> -> raw.entries
                .filter { it.key is String && it.value != null }
                .associate { (it.key as String) to it.value!! }

            else -> null
        }
    }

    /**
     * Returns true if the holdout id is on server but not present in local storage
     * (neither in "in holdout" nor "not in holdout" saved lists).
     */
    private fun isOnServerButNotInLocal(
        id: Int,
        savedHoldoutIds: List<Int>?,
        savedNotInHoldoutIds: List<Int>?
    ): Boolean =
        id !in (savedHoldoutIds ?: emptyList()) && id !in (savedNotInHoldoutIds ?: emptyList())

    /**
     * Returns true if the holdout id is present in the server's holdout id list.
     */
    private fun isIdPresentOnServer(id: Int, serverHoldoutIds: List<Int>): Boolean =
        id in serverHoldoutIds

    /**
     * Returns true if the holdout is applicable to the feature (global holdout or feature id in holdout's featureIds).
     */
    private fun isHoldoutApplicableToFeature(holdout: HoldoutGroup, featureId: Int?): Boolean =
        holdout.isGlobal == true || (featureId != null && holdout.featureIds?.contains(featureId) == true)

    /**
     * Update debug event props with decision keys
     * @param debugEventProps Debug event props
     * @param decision Decision
     */
    private fun updateDebugEventProps(
        debugEventProps: MutableMap<String, Any>, decision: MutableMap<String, Any>
    ) {
        val decisionKeys = extractDecisionKeys(decision)

        val featureKey = decision["featureKey"] as? String ?: ""
        val rolloutKey = decision["rolloutKey"] as? String
        val rolloutVariationId = decision["rolloutVariationId"]
        val experimentKey = decision[Constants.KEY_EXPERIMENT_KEY] as? String
        val experimentVariationId = decision["experimentVariationId"]

        val featurePrefix = if (featureKey.isNotEmpty()) "${featureKey}_" else ""

        val sb = StringBuilder("Flag decision given for feature:").append(featureKey).append('.')
        if (!rolloutKey.isNullOrEmpty() && rolloutVariationId != null) {
            val rolloutSuffix = rolloutKey.removePrefix(featurePrefix)
            sb.append(" Got rollout:").append(rolloutSuffix).append(" with variation:")
                .append(rolloutVariationId)
        }
        if (!experimentKey.isNullOrEmpty() && experimentVariationId != null) {
            val expSuffix = experimentKey.removePrefix(featurePrefix)
            sb.append(" and experiment:").append(expSuffix).append(" with variation:")
                .append(experimentVariationId)
        }

        debugEventProps["msg"] = sb.toString()
        debugEventProps.putAll(decisionKeys)
    }
}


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
package com.wingify

import com.vwo.packages.logger.enums.LogLevelEnum
import com.wingify.constants.Constants
import com.wingify.interfaces.networking.HttpMethods
import com.wingify.models.Settings
import com.wingify.models.user.WingifyInitOptions
import com.wingify.packages.network_layer.manager.BatchManager
import com.wingify.packages.network_layer.manager.OnlineBatchUploadManager
import com.wingify.packages.segmentation_evaluator.core.SegmentationManager
import com.wingify.packages.storage.Storage
import com.wingify.services.HooksManager
import com.wingify.services.LoggerService
import com.wingify.services.PanicManager
import com.wingify.services.SettingsManager
import com.wingify.services.TroubleshootingMode
import com.wingify.utils.KeyedLockUtil
import com.wingify.utils.MegGroupPartitionUtil
import com.wingify.utils.UsageStats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * ServiceContainer manages all services required for VWO SDK operations.
 * This ensures each VWO instance has its own isolated set of services,
 * preventing conflicts when multiple accounts are used.
 */
class ServiceContainer(
    private var settingsManager: SettingsManager?,
    private val options: WingifyInitOptions,
    private var settings: Settings?,
    private var loggerService: LoggerService?
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val hooksManager: HooksManager = HooksManager(options.integrations)
    private val segmentationManager = SegmentationManager()
    /**
     * Per-thread segmentation manager used during parallel [com.wingify.api.GetFlagsAPI] evaluation.
     * Falls back to [segmentationManager] when unset.
     */
    private val evalSegmentationManager = ThreadLocal<SegmentationManager?>()
    private val batchManager = BatchManager
    val onlineBatchUploadManager = OnlineBatchUploadManager()
    /**
     * Nested defer count for immediate batch uploads.
     * Concurrent [com.wingify.api.GetFlagsAPI.getFlags] calls share this container;
     * a boolean would race and clear deferral while another evaluation is still running.
     */
    private val deferImmediateBatchUploadCount = AtomicInteger(0)
    lateinit var usageStats: UsageStats
    internal var storage: Storage? = null

    /** Campaign+variation already sent for a user this session; drops MEG sibling double-stash. */
    internal val sentVariationShownKeys: MutableSet<String> =
        Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    /** Manages panic-mode and force-refresh signals from DaCDN. Long-lived per account. */
    val panicManager = PanicManager()

    /** Registered by WingifyClient so NetworkUtil can trigger a settings refresh without a circular import. */
    @Volatile
    private var forceRefreshHandler: (() -> Boolean)? = null

    /** True while at least one getFlags evaluation is deferring immediate uploads. */
    val deferImmediateBatchUpload: Boolean
        get() = deferImmediateBatchUploadCount.get() > 0

    /** Begins a nested defer scope. Must be paired with [endDeferImmediateBatchUpload]. */
    fun beginDeferImmediateBatchUpload() {
        deferImmediateBatchUploadCount.incrementAndGet()
    }

    /**
     * Ends a nested defer scope.
     * @return true when this was the outermost scope (count reached zero).
     */
    fun endDeferImmediateBatchUpload(): Boolean {
        while (true) {
            val current = deferImmediateBatchUploadCount.get()
            if (current <= 0) return false
            if (deferImmediateBatchUploadCount.compareAndSet(current, current - 1)) {
                return current == 1
            }
        }
    }

    init {
        settingsManager?.serviceContainer = this
        panicManager.loggerService = loggerService
        panicManager.setOnPanicActivated {
            val discardedCount = batchManager.discardQueuedEvents(this)
            if (discardedCount > 0) {
                LoggerService.infoLog(
                    key = "EVENTS_DISCARDED_DUE_TO_PANIC_MODE",
                    data = mapOf("count" to discardedCount.toString()),
                    serviceContainer = this
                )
            }
        }
    }

    /**
     * Returns the LoggerService class for static method access
     * @return LoggerService class
     */
    fun getLoggerService(): LoggerService? {
        return loggerService
    }

    fun setLoggerService(loggerService: LoggerService) {
        this.loggerService = loggerService
        panicManager.loggerService = loggerService
    }

    /**
     * Returns the SettingsManager instance
     * @return SettingsManager instance
     */
    fun getSettingsManager(): SettingsManager? {
        return settingsManager
    }

    /**
     * Sets the SettingsManager instance
     * @param settingsManager SettingsManager instance
     */
    fun setSettingsManager(settingsManager: SettingsManager) {
        this.settingsManager = settingsManager
    }

    /**
     * Returns the HooksManager instance
     * @return HooksManager instance
     */
    fun getHooksManager(): HooksManager {
        return hooksManager
    }

    /**
     * Returns the initialization options for this SDK instance.
     */
    fun getInitOptions(): WingifyInitOptions {
        return options
    }

    /**
     * Returns the BatchManager instance (static for now due to existing architecture)
     * @return BatchManager instance
     */
    internal fun getBatchManager(): BatchManager {
        return batchManager
    }

    /**
     * Returns the SegmentationManager instance
     * @return SegmentationManager instance
     */
    fun getSegmentationManager(): SegmentationManager {
        return evalSegmentationManager.get() ?: segmentationManager
    }

    /**
     * Binds a thread-local [SegmentationManager] for the current getFlags evaluation worker.
     *
     * @param manager Segmentation manager scoped to this evaluation thread.
     */
    internal fun setEvalSegmentationManager(manager: SegmentationManager) {
        evalSegmentationManager.set(manager)
    }

    /**
     * Clears the thread-local [SegmentationManager] after a getFlags evaluation worker finishes.
     */
    internal fun clearEvalSegmentationManager() {
        evalSegmentationManager.remove()
    }

    /**
     * Returns the Settings instance
     * @return Settings instance
     */
    fun getSettings(): Settings? {
        return settings
    }

    /**
     * True when DaCDN troubleshooting is live for this hashed uuid
     * (the id UserIdUtil picked, not raw `context.id`).
     *
     * @param userUuid Hashed uuid to gate against; blank is account-level.
     * @return `true` when troubleshooting may upload for this uuid.
     */
    fun isTroubleshootingEnabledForUuid(userUuid: String?): Boolean {
        return TroubleshootingMode(settings).isEnabledForUuid(userUuid)
    }

    /**
     * Resolves the request host for the given HTTP method.
     * Valid gateway config overrides new/legacy hosts. On gateway parse failure, falls back to
     * new endpoints (edge/collect) or legacy hosts. POST requests append [Settings.collectionPrefix]
     * when present for both new and legacy modes.
     */
    fun resolveHost(httpMethod: HttpMethods): String {
        if (options.gatewayService.isNotEmpty() && settingsManager?.isGatewayHostValid == true) {
            return settingsManager?.hostname.orEmpty()
        }
        if (options.isWingifySDKActive) {
            val host = when (httpMethod) {
                HttpMethods.GET -> Constants.EDGE_HOST_NAME
                HttpMethods.POST -> Constants.COLLECT_HOST_NAME
            }
            return appendCollectionPrefixForPost(httpMethod, host)
        }
        return resolveLegacyHost(httpMethod)
    }

    /**
     * Resolves the URL scheme for network requests.
     */
    fun resolveScheme(): String {
        if (options.gatewayService.isNotEmpty() && settingsManager?.isGatewayHostValid == true) {
            return settingsManager?.protocol ?: Constants.HTTPS_PROTOCOL
        }
        return Constants.HTTPS_PROTOCOL
    }

    /**
     * Resolves the host for [Constants.EVENT_BATCH_ENDPOINT] uploads.
     * Gateway is intentionally skipped because the batch endpoint is not served on the gateway.
     * Wingify SDK uses [Constants.COLLECT_HOST_NAME]; legacy VWO SDK uses [Constants.HOST_NAME].
     */
    fun resolveBatchUploadHost(): String {
        if (options.isWingifySDKActive) {
            return appendCollectionPrefixForPost(HttpMethods.POST, Constants.COLLECT_HOST_NAME)
        }
        return appendCollectionPrefixForPost(HttpMethods.POST, Constants.HOST_NAME)
    }

    /**
     * Resolves the URL scheme for batch event uploads (always HTTPS; gateway is not used).
     */
    fun resolveBatchUploadScheme(): String = Constants.HTTPS_PROTOCOL

    /**
     * Legacy hostname, with [Settings.collectionPrefix] applied on POST.
     *
     * @param httpMethod GET vs POST; collectionPrefix applies only to POST.
     * @return Legacy hostname, possibly with collectionPrefix.
     */
    private fun resolveLegacyHost(httpMethod: HttpMethods): String {
        val host = settingsManager?.hostname.orEmpty()
        return appendCollectionPrefixForPost(httpMethod, host)
    }

    /**
     * Appends [Settings.collectionPrefix] to POST hosts. The combined value is stored in
     * [RequestModel.url] and passed through [NetworkClient.constructUrl] as the authority segment.
     */
    private fun appendCollectionPrefixForPost(httpMethod: HttpMethods, host: String): String {
        if (httpMethod != HttpMethods.POST) {
            return host
        }
        val collectionPrefix = settings?.collectionPrefix
        if (!collectionPrefix.isNullOrEmpty()) {
            return "$host/$collectionPrefix"
        }
        return host
    }

    /**
     * Returns the base URL for POST API requests (legacy alias for [resolveHost]).
     */
    fun getBaseUrl(): String = resolveHost(HttpMethods.POST)

    fun setSettings(settings: Settings) {
        this.settings = settings
    }

    fun getAccountId(): Int {
        return settingsManager?.accountId ?: options?.accountId ?: 0
    }

    fun getSdkKey(): String {
        return settingsManager?.sdkKey ?: options?.sdkKey ?: ""
    }

    /**
     * Runs [block] under the flag lock for this account, [featureKey], and [userId].
     *
     * The lock key includes [getAccountId] and [getSdkKey], so two accounts in one process do not
     * share a mutex. A null [userId] uses the same key as an empty user id. Same-thread re-entry
     * of that key is safe.
     *
     * @param featureKey Feature whose storage read-modify-write is being protected.
     * @param userId User the flag decision is for, or null when the caller has no user id.
     * @param block Critical section to execute under the lock.
     * @return The result of [block].
     */
    inline fun <T> withFlagLock(
        featureKey: String,
        userId: String?,
        block: () -> T,
    ): T {
        val key = KeyedLockUtil.flagLockKey(getAccountId(), getSdkKey(), featureKey, userId)
        return KeyedLockUtil.withLock(key, block)
    }

    /**
     * Holds the flag locks for [featureKey] and every MEG sibling for the duration of [block].
     *
     * Locks are acquired in lexicographic feature-key order so two threads evaluating siblings cannot
     * deadlock. [withFlagLock] on any of those keys from the same thread re-enters without waiting.
     * A flag that is not in a multi-member MEG group takes only its own lock.
     *
     * @param settings Account settings used to resolve MEG group membership.
     * @param featureKey Feature key being evaluated.
     * @param userId User the flag decision is for, or null when the caller has no user id.
     * @param block Flag evaluation to run once every required lock is held.
     * @return The result of [block].
     */
    fun <T> withFlagLocksForEvaluation(
        settings: Settings,
        featureKey: String,
        userId: String?,
        block: () -> T,
    ): T {
        val featureKeys = MegGroupPartitionUtil.megMemberFeatureKeys(settings, featureKey)
        if (featureKeys.size == 1) {
            return withFlagLock(featureKeys.single(), userId, block)
        }
        return acquireFlagLocksInOrder(featureKeys, userId, 0, block)
    }

    /**
     * Acquires [featureKeys] from [index] onward, then runs [block].
     *
     * [featureKeys] must already be sorted. Each lock stays held until [block] returns.
     *
     * @param featureKeys Sorted feature keys to lock.
     * @param userId User id included in each lock key. Null uses the same key as an empty user id.
     * @param index Next key to acquire. [block] runs when [index] is past the end of [featureKeys].
     * @param block Work to run after every key is held.
     * @return The result of [block].
     */
    private fun <T> acquireFlagLocksInOrder(
        featureKeys: List<String>,
        userId: String?,
        index: Int,
        block: () -> T,
    ): T {
        if (index >= featureKeys.size) {
            return block()
        }
        return withFlagLock(featureKeys[index], userId) {
            acquireFlagLocksInOrder(featureKeys, userId, index + 1, block)
        }
    }

    /**
     * Registers the handler that WingifyClient uses to perform a force settings refresh.
     *
     * @param handler Callback that fetches and applies fresh settings.
     */
    fun setForceRefreshHandler(handler: () -> Boolean) {
        forceRefreshHandler = handler
    }

    /**
     * Runs [target] on this container's background coroutine scope.
     *
     * @param target Work to execute off the calling thread.
     */
    fun executeOnCoroutine(target: () -> Unit) {
        scope.launch { target() }
    }

    /**
     * Triggers a force settings refresh if one isn't already in progress.
     * Runs the registered [forceRefreshHandler] on a background coroutine and releases
     * the refresh lock when done.
     *
     * @param isRefreshFromPanicClear true when the refresh followed a panic clear (SDK_REENABLED log).
     */
    fun triggerForceRefresh(isRefreshFromPanicClear: Boolean = false) {
        if (!panicManager.tryStartRefresh()) {
            LoggerService.debugLog(
                key = "FORCE_REFRESH_ALREADY_IN_PROGRESS",
                serviceContainer = this
            )
            return
        }
        val handler = forceRefreshHandler ?: run {
            getLoggerService()?.log(LogLevelEnum.WARN, "FORCE_REFRESH_HANDLER_NOT_REGISTERED", null)
            panicManager.abandonPendingForceRefresh()
            panicManager.finishRefresh(shouldLog = false)
            return
        }
        executeOnCoroutine {
            var refreshSucceeded = false
            try {
                refreshSucceeded = handler()
            } finally {
                if (refreshSucceeded) {
                    panicManager.recordForceRefreshApplied()
                } else {
                    panicManager.abandonPendingForceRefresh()
                }
                panicManager.finishRefresh(
                    isRefreshFromPanicClear,
                    shouldLog = refreshSucceeded,
                )
                if (panicManager.hasPendingForceRefresh()) {
                    triggerForceRefresh()
                }
            }
        }
    }
}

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
import com.vwo.sdk.fme.BuildConfig
import com.wingify.constants.Constants.DEVICE_TYPE_MOBILE
import com.wingify.constants.Constants.PLATFORM
import com.wingify.constants.Constants.SDK_NAME
import com.wingify.interfaces.IWingifyInitCallback
import com.wingify.interfaces.IWingifyListener
import com.wingify.models.user.FlagCollection
import com.wingify.models.user.GetFlag
import com.wingify.models.user.WingifyInitOptions
import com.wingify.models.user.WingifyUserContext
import com.wingify.packages.logger.transports.ConsoleTransport
import com.wingify.providers.StorageProvider
import com.wingify.utils.ConsentGuard
import com.wingify.utils.DeviceInfo
import com.wingify.utils.SDKMetaUtil
import com.wingify.utils.UsageStats
import com.wingify.utils.deviceTypeLookupError
import com.wingify.utils.formatUserAgent
import com.wingify.utils.unsupportedDeviceWarning
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlin.system.measureTimeMillis

/**
 * Public entry point for the Wingify Feature Management and Experimentation SDK.
 *
 * Each [init] call creates an isolated client instance per account. Legacy integrations should
 * continue using [com.vwo.VWO].
 */
open class Wingify protected constructor(
    settings: String?,
    options: WingifyInitOptions,
    wingifyBuilder: WingifyBuilder,
    // Frozen by init() before any async work, then threaded here: [options] is the caller's
    // mutable object, so deriving the key from it at construction time can disagree with the
    // key init() already wrote state and cached this client under.
    private val accountKey: String,
) : WingifyClient(settings, options, wingifyBuilder) {

    /**
     * Compatibility overload for subclasses compiled against releases before 1.82.0.
     *
     * Recomputes the key from [options], which is only safe because no init() is involved when a
     * subclass calls this itself. Not HIDDEN or synthetic: javac refuses to call synthetic
     * constructors, so a client rebuilding a subclass would fail to compile against this SDK.
     */
    protected constructor(
        settings: String?,
        options: WingifyInitOptions,
        wingifyBuilder: WingifyBuilder,
    ) : this(settings, options, wingifyBuilder, getAccountKey(options.accountId, options.sdkKey))

    /**
     * Evaluates a feature flag asynchronously.
     */
    fun getFlag(featureKey: String, context: WingifyUserContext, listener: IWingifyListener) {
        thread(start = true) {
            try {
                val flag = GetFlag.wrap(super.getFlag(featureKey, context))
                listener.onSuccess(flag)
            } catch (e: Exception) {
                listener.onFailure(e.message ?: e.toString())
            }
        }
    }

    /**
     * Evaluates a feature flag synchronously.
     */
    fun getFlag(featureKey: String, context: WingifyUserContext): GetFlag {
        return GetFlag.wrap(super.getFlag(featureKey, context))
    }

    /**
     * Fetches one feature flag without enqueueing variationShown.
     *
     * @param featureKey Feature key to evaluate.
     * @param context User context for evaluation.
     * @return [GetFlag]. Call [GetFlag.exposeResult] to send the deferred impression.
     */
    fun fetchFlag(featureKey: String, context: WingifyUserContext): GetFlag {
        return GetFlag.wrap(super.fetchFlag(featureKey, context))
    }

    /**
     * Evaluates multiple feature flags synchronously.
     *
     * @param flagNames Feature keys to evaluate, or null/empty to evaluate all flags from settings.
     * @param context User context for evaluation.
     * @param publicApi Unused; retained for binary compatibility with hybrid SDK callers.
     * @return [FlagCollection] keyed by feature key.
     */
    fun getFlags(
        flagNames: Array<String>?,
        context: WingifyUserContext,
        @Suppress("UNUSED_PARAMETER") publicApi: Boolean = true,
    ): FlagCollection {
        return super.getFlags(flagNames, context)
    }

    /**
     * Fetches multiple feature flags without enqueueing variationShown.
     *
     * @param flagNames Feature keys to evaluate, or null/empty to evaluate all flags from settings.
     * @param context User context for evaluation.
     * @return [FlagCollection] keyed by feature key. Call [GetFlag.exposeResult] on each flag to send deferred impressions.
     */
    override fun fetchFlags(flagNames: Array<String>?, context: WingifyUserContext): FlagCollection {
        return super.fetchFlags(flagNames, context)
    }

    /**
     * Exposes a deferred variationShown impression using only the feature key and user context.
     *
     * Use after process death, when the flag returned by [fetchFlag] / [fetchFlags] is gone.
     *
     * @param featureKey Feature key whose deferred impression should be sent.
     * @param context User context for the evaluation.
     * @return `true` when an impression was enqueued.
     */
    override fun exposeResult(featureKey: String, context: WingifyUserContext): Boolean {
        return super.exposeResult(featureKey, context)
    }

    /**
     * Returns the current initialization state for this instance's account.
     *
     * Only meaningful for a client received from [init]; it reports [SDKState.SDK_NOT_INITIALIZED]
     * once that account is cleared via [clearInstance] or [clearAllInstances],
     * [SDKState.SDK_INIT_FAILED] after a failed first init, and [SDKState.SDK_TURNED_OFF] while panic is on.
     *
     * Safe to call from any thread; never blocks.
     */
    fun getState(): SDKState = getAccountState(accountKey)

    companion object {
        private val accountStates: ConcurrentHashMap<String, SDKState> = ConcurrentHashMap()
        private val clientInstances: ConcurrentHashMap<String, WingifyClient> = ConcurrentHashMap()

        internal fun getAccountKey(accountId: Int?, sdkKey: String?): String {
            return "${accountId ?: 0}_${sdkKey ?: ""}"
        }

        internal fun getAccountState(accountKey: String): SDKState {
            return accountStates[accountKey] ?: SDKState.SDK_NOT_INITIALIZED
        }

        private fun setAccountState(accountKey: String, state: SDKState) {
            accountStates[accountKey] = state
        }

        private fun getExistingInstance(accountKey: String): WingifyClient? {
            return clientInstances[accountKey]
        }

        private fun cacheInstance(accountKey: String, instance: WingifyClient) {
            clientInstances[accountKey] = instance
        }

        internal fun setInstance(
            options: WingifyInitOptions,
            accountId: Int?,
            sdkKey: String?,
            factory: (String?, WingifyInitOptions, WingifyBuilder, String) -> WingifyClient,
        ): WingifyClient {
            val accountKey = getAccountKey(accountId, sdkKey)
            val builder: WingifyBuilder = options.wingifyBuilder ?: WingifyBuilder(options)
            builder.setLogger()
                .setContext()
                .setSharePreferences()
                .setSettingsManager(accountId, sdkKey)
                .setStorage()
                .setNetworkManager()
                .setSegmentation()

            SDKMetaUtil.configureFromInitOptions(options)
            val deviceInfo = DeviceInfo()
            val context = options.context
            deviceTypeLookupError(context)?.let { key ->
                builder.getLoggerService()?.log(LogLevelEnum.ERROR, key, null)
            }
            val deviceType = context?.let(deviceInfo::getDeviceType).orEmpty()
                .ifBlank { DEVICE_TYPE_MOBILE }
            unsupportedDeviceWarning(deviceType)?.let { key ->
                builder.getLoggerService()?.log(LogLevelEnum.WARN, key, null)
            }
            StorageProvider.userAgent = formatUserAgent(
                platform = PLATFORM,
                sdkVersion = BuildConfig.SDK_VERSION,
                osRelease = deviceInfo.getOsVersion(),
                deviceType = deviceType,
            )
            val serviceContainer = builder.createServiceContainer(null, options)
            val settings = builder.getSettings(false)

            val wingifyInstance = factory(settings, options, builder, accountKey)
            wingifyInstance.processedSettings?.let { serviceContainer.setSettings(it) }
            wingifyInstance.isSettingsValid = builder.isSettingsValid
            wingifyInstance.settingsFetchTime = builder.settingsFetchTime
            builder.setWingifyClient(wingifyInstance)
            val usageStats = UsageStats()
            usageStats.collectStats(options, serviceContainer)
            serviceContainer.usageStats = usageStats

            return wingifyInstance
        }

        internal fun initWithFactory(
            options: WingifyInitOptions,
            factory: (String?, WingifyInitOptions, WingifyBuilder, String) -> WingifyClient,
            onSuccess: (WingifyClient, String) -> Unit,
            onFailure: (String) -> Unit,
        ) {
            // Snapshot the account identity once, before any async work. [options] is the caller's
            // mutable object and this coroutine suspends in the settings fetch, so reading it
            // again later would let the state key, the cache key and the client disagree.
            val accountId = options.accountId
            val sdkKey = options.sdkKey
            val accountKey = getAccountKey(accountId, sdkKey)
            val currentState = getAccountState(accountKey)
            val initialLogger = ConsoleTransport(LogLevelEnum.INFO)
            val stateListener = options.sdkStateListener

            // Caller code must never break init: a throw here would escape init() with the account
            // already stored as SDK_INITIALIZING and no work scheduled, wedging that account. Two
            // outcomes must also never collapse into one — an onFailure that throws inside the
            // try below would be caught and reported a second time.
            fun invokeSafely(what: String, block: () -> Unit) {
                try {
                    block()
                } catch (e: Exception) {
                    initialLogger.log(LogLevelEnum.ERROR, "$what threw: $e")
                }
            }

            fun emitState(state: SDKState) = invokeSafely("sdkStateListener handling $state") {
                stateListener?.onSdkStateChanged(state)
            }

            fun invokeInitCallback(callback: () -> Unit) = invokeSafely("init callback", callback)

            fun notifyState(state: SDKState) {
                setAccountState(accountKey, state)
                emitState(state)
            }

            fun failInit(message: String) {
                notifyState(SDKState.SDK_INIT_FAILED)
                invokeInitCallback { onFailure(message) }
            }

            if (currentState == SDKState.SDK_INITIALIZING) {
                initialLogger.log(LogLevelEnum.INFO, "Account $accountKey is already initializing")
                emitState(SDKState.SDK_INITIALIZING)
                // No deferred replay: the caller is told to wait rather than left hanging.
                invokeInitCallback {
                    onFailure(
                        "Wingify initialization is already in progress for account $accountKey",
                    )
                }
                return
            }

            if (currentState == SDKState.SDK_INITIALIZED || currentState == SDKState.SDK_TURNED_OFF) {
                val existingInstance = getExistingInstance(accountKey)
                if (existingInstance != null) {
                    initialLogger.log(
                        LogLevelEnum.INFO,
                        "Account $accountKey has already been initialized",
                    )
                    emitState(currentState)
                    invokeInitCallback {
                        onSuccess(
                            existingInstance,
                            "Wingify already initialized for this account",
                        )
                    }
                    return
                } else {
                    // Reachable when clearInstance()/clearAllInstances() drops the cached client
                    // between our state read and this lookup; reset so the transition below is
                    // not SDK_INITIALIZED -> SDK_INITIALIZING.
                    notifyState(SDKState.SDK_NOT_INITIALIZED)
                }
            }

            notifyState(SDKState.SDK_INITIALIZING)

            CoroutineScope(Dispatchers.IO).launch {
                try {
                    if (sdkKey.isNullOrEmpty()) {
                        failInit(
                            "SDK key is required to initialize Wingify. Please provide the sdkKey in the options.",
                        )
                        return@launch
                    }

                    if (accountId == null || accountId == 0) {
                        failInit(
                            "Account ID is required to initialize Wingify. Please provide the accountId in the options.",
                        )
                        return@launch
                    }

                    lateinit var client: WingifyClient
                    val sdkInitTime = measureTimeMillis {
                        client = setInstance(options, accountId, sdkKey, factory)
                    }

                    // No settings means later flag calls return a disabled flag. Fail here instead.
                    // Wrong key, invalid schema, and a failed fetch all land here. Polling is not
                    // started: a failed first init must not leave a settings poller behind.
                    if (client.processedSettings == null) {
                        failInit(
                            "Wingify initialization failed for account $accountKey: settings could not be loaded",
                        )
                        return@launch
                    }

                    val serviceContainer = client.createServiceContainer()
                    if (options.sdkName == SDK_NAME) {
                        client.sendSdkInitEvent(serviceContainer)
                    }
                    client.sendUsageStats(sdkInitTime, serviceContainer)

                    cacheInstance(accountKey, client)
                    serviceContainer.panicManager.setOnPanicChanged { active ->
                        val current = getAccountState(accountKey)
                        if (current == SDKState.SDK_INIT_FAILED || current == SDKState.SDK_NOT_INITIALIZED) {
                            return@setOnPanicChanged
                        }
                        notifyState(if (active) SDKState.SDK_TURNED_OFF else SDKState.SDK_INITIALIZED)
                    }
                    // Panic already latched in the constructor; do not also emit SDK_INITIALIZED.
                    val readyState = if (serviceContainer.panicManager.isPanicActive()) {
                        SDKState.SDK_TURNED_OFF
                    } else {
                        SDKState.SDK_INITIALIZED
                    }
                    notifyState(readyState)
                    invokeInitCallback { onSuccess(client, "Wingify initialized successfully") }

                    // Post-success work is fire-and-forget: init already succeeded, so a throw here
                    // must not be reported as a failure.
                    try {
                        // Batch upload first: it carries user events, so polling must not be able
                        // to starve it by throwing here.
                        serviceContainer.getBatchManager().let {
                            it.initBatchManager(serviceContainer)
                            it.sdkDataManager = StorageProvider.sdkDataManager
                            it.start(it.initName, null)
                        }
                        // Polling starts only now: a failed init must not leave a polling thread
                        // fetching settings for a client that was never handed to the caller.
                        client.wingifyBuilder.initPolling()
                    } catch (e: Exception) {
                        initialLogger.log(LogLevelEnum.ERROR, "post-init background start threw: $e")
                    }
                } catch (exception: Exception) {
                    failInit(
                        "Wingify initialization failed for account $accountKey: ${exception.message}",
                    )
                }
            }
        }

        /**
         * Initializes the Wingify SDK for the account defined in [options].
         */
        @JvmStatic
        fun init(options: WingifyInitOptions, initListener: IWingifyInitCallback) {
            initWithFactory(options, ::Wingify, onSuccess = { client, message ->
                initListener.wingifyInitSuccess(client as Wingify, message)
            }, onFailure = initListener::wingifyInitFailed)
        }

        /**
         * Returns a cached client instance for the account, or null if not initialized.
         */
        internal fun getClientInstance(accountId: Int?, sdkKey: String?): WingifyClient? {
            return getExistingInstance(getAccountKey(accountId, sdkKey))
        }

        /**
         * Returns a cached Wingify instance for the account, or null if not initialized.
         */
        @JvmStatic
        fun getInstance(accountId: Int?, sdkKey: String?): Wingify? {
            return getClientInstance(accountId, sdkKey) as? Wingify
        }

        /**
         * Returns the current initialization state for an account without needing a client.
         *
         * Unlike the instance-level `getState()`, this works before the first [init] completes, so
         * it can be polled while the SDK is still initializing. Reports
         * [SDKState.SDK_NOT_INITIALIZED] for an account that was never initialized,
         * [SDKState.SDK_INIT_FAILED] after a failed first init, and [SDKState.SDK_TURNED_OFF] while panic is on.
         *
         * Safe to call from any thread; never blocks.
         */
        @JvmStatic
        fun getState(accountId: Int?, sdkKey: String?): SDKState {
            return getAccountState(getAccountKey(accountId, sdkKey))
        }

        /**
         * Clears the cached instance for an account so the next [init] runs fresh setup.
         *
         * Also forgets in-memory consent wipe-once state so a later deny after re-init
         * deletes newly stored decisions.
         */
        @JvmStatic
        fun clearInstance(accountId: Int?, sdkKey: String?) {
            val accountKey = getAccountKey(accountId, sdkKey)
            clientInstances.remove(accountKey)
            setAccountState(accountKey, SDKState.SDK_NOT_INITIALIZED)
            ConsentGuard.clearWipedUserIds()
        }

        /**
         * Clears all cached instances and resets initialization state.
         *
         * Also forgets in-memory consent wipe-once state so a later deny after re-init
         * deletes newly stored decisions.
         */
        @JvmStatic
        fun clearAllInstances() {
            clientInstances.clear()
            accountStates.clear()
            ConsentGuard.clearWipedUserIds()
        }
    }
}

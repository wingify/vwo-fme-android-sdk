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

import com.vwo.utils.DummySettingsReader
import com.wingify.interfaces.IWingifyInitCallback
import com.wingify.models.user.WingifyInitOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Covers [Wingify.getInstance]: the process-wide per-account cache that [Wingify.init] fills.
 *
 * The cache outlives a test, so it is cleared before each one.
 */
class WingifyGetInstanceTest {

    private val sdkKey = "valid-sdk-key"
    // Distinct from any other test class so a stale cache entry cannot be mistaken for ours.
    private val accountId = 771_001

    @Before
    fun setUp() {
        Wingify.clearAllInstances()
    }

    // ---------- happy cases ----------

    @Test
    fun afterInit_returnsTheInstanceDeliveredToTheCallback() {
        val callbackInstance = initAndAwaitSuccess()

        val cached = Wingify.getInstance(accountId, sdkKey)

        assertNotNull("initialized account must be cached", cached)
        assertSame("getInstance must return the callback's instance", callbackInstance, cached)
    }

    @Test
    fun repeatedCalls_returnTheSameCachedInstance() {
        val callbackInstance = initAndAwaitSuccess()

        val first = Wingify.getInstance(accountId, sdkKey)
        val second = Wingify.getInstance(accountId, sdkKey)

        assertSame(first, second)
        assertSame(callbackInstance, second)
    }

    /** A duplicate init for an initialized account returns the cache, so the lookup must too. */
    @Test
    fun duplicateInit_keepsTheSameCachedInstance() {
        val callbackInstance = initAndAwaitSuccess()
        initAndAwaitSuccess()

        assertSame(callbackInstance, Wingify.getInstance(accountId, sdkKey))
    }

    // ---------- failing cases ----------

    @Test
    fun beforeAnyInit_returnsNull() {
        assertNull(Wingify.getInstance(accountId, sdkKey))
    }

    /** While the first init is still running there is nothing cached yet. */
    @Test
    fun whileInitializing_returnsNull() {
        val gate = CountDownLatch(1)
        val done = CountDownLatch(1)
        Wingify.init(options(gate = gate), callback(done))

        try {
            // Proves init really is parked in its settings fetch, not merely started.
            assertEquals(SDKState.SDK_INITIALIZING, Wingify.getState(accountId, sdkKey))
            assertNull(
                "an in-flight account must not be reported as available",
                Wingify.getInstance(accountId, sdkKey),
            )
        } finally {
            gate.countDown()
        }

        assertTrue("init never finished", done.await(10, TimeUnit.SECONDS))
        assertNotNull("cache must be filled once init finished", Wingify.getInstance(accountId, sdkKey))
    }

    @Test
    fun afterFailedInit_returnsNull() {
        val done = CountDownLatch(1)
        var failure: String? = null
        val options = options().apply { sdkKey = null }

        Wingify.init(options, object : IWingifyInitCallback {
            override fun wingifyInitSuccess(wingify: Wingify, message: String) = done.countDown()
            override fun wingifyInitFailed(message: String) {
                failure = message
                done.countDown()
            }
        })

        assertTrue("init never terminated", done.await(10, TimeUnit.SECONDS))
        assertNotNull("a failed init is still a failure", failure)
        assertNull("a failed init must not be cached", Wingify.getInstance(accountId, null))
    }

    @Test
    fun afterClearInstance_returnsNull() {
        initAndAwaitSuccess()

        Wingify.clearInstance(accountId, sdkKey)

        assertNull(Wingify.getInstance(accountId, sdkKey))
    }

    @Test
    fun afterClearAllInstances_returnsNull() {
        initAndAwaitSuccess()

        Wingify.clearAllInstances()

        assertNull(Wingify.getInstance(accountId, sdkKey))
    }

    @Test
    fun differentAccountId_returnsNull() {
        initAndAwaitSuccess()

        assertNull(Wingify.getInstance(accountId + 1, sdkKey))
    }

    @Test
    fun wrongSdkKey_returnsNull() {
        initAndAwaitSuccess()

        assertNull(
            "the cache key is accountId + sdkKey, so a different key must miss",
            Wingify.getInstance(accountId, "other-sdk-key"),
        )
    }

    @Test
    fun nullArguments_returnNull() {
        initAndAwaitSuccess()

        assertNull(Wingify.getInstance(null, null))
        assertNull(Wingify.getInstance(accountId, null))
        assertNull(Wingify.getInstance(null, sdkKey))
    }

    // ---------- getState ----------

    @Test
    fun staticGetState_beforeAnyInit_isNotInitialized() {
        assertEquals(SDKState.SDK_NOT_INITIALIZED, Wingify.getState(accountId, sdkKey))
    }

    @Test
    fun staticGetState_afterInit_isInitialized() {
        initAndAwaitSuccess()

        assertEquals(SDKState.SDK_INITIALIZED, Wingify.getState(accountId, sdkKey))
    }

    @Test
    fun staticGetState_afterClearInstance_isNotInitialized() {
        initAndAwaitSuccess()

        Wingify.clearInstance(accountId, sdkKey)

        assertEquals(SDKState.SDK_NOT_INITIALIZED, Wingify.getState(accountId, sdkKey))
    }

    @Test
    fun instanceGetState_afterInit_isInitialized() {
        assertEquals(SDKState.SDK_INITIALIZED, initAndAwaitSuccess().getState())
    }

    @Test
    fun instanceGetState_afterClearInstance_isNotInitialized() {
        val instance = initAndAwaitSuccess()

        Wingify.clearInstance(accountId, sdkKey)

        assertEquals(SDKState.SDK_NOT_INITIALIZED, instance.getState())
    }

    /**
     * The client binds to its account at construction. Host apps reuse the options object, so a
     * key recomputed per call would silently report a different account's state.
     */
    @Test
    fun instanceGetState_ignoresLaterMutationOfTheCallersOptions() {
        val reused = options()
        val instance = initAndAwaitSuccess(reused)
        assertEquals(SDKState.SDK_INITIALIZED, instance.getState())

        reused.accountId = accountId + 1

        assertEquals(SDKState.SDK_INITIALIZED, instance.getState())
    }

    /**
     * The other half of that window: [Wingify.init] suspends in its settings fetch, so a mutation
     * made after it returns lands before the client is constructed. State, cache key and the
     * client itself must all stay on the account init started with.
     */
    @Test
    fun initInFlight_ignoresMidInitMutationOfTheCallersOptions() {
        val gate = CountDownLatch(1)
        val done = CountDownLatch(1)
        var instance: Wingify? = null
        val reused = options(gate = gate)

        Wingify.init(reused, object : IWingifyInitCallback {
            override fun wingifyInitSuccess(wingify: Wingify, message: String) {
                instance = wingify
                done.countDown()
            }

            override fun wingifyInitFailed(message: String) = done.countDown()
        })

        // init() has returned but the coroutine is parked in the settings fetch, before the
        // client exists, so this mutation would otherwise be baked into the client.
        assertEquals(SDKState.SDK_INITIALIZING, Wingify.getState(accountId, sdkKey))
        reused.accountId = accountId + 1
        reused.sdkKey = "mutated-sdk-key"
        gate.countDown()

        assertTrue("init never finished", done.await(10, TimeUnit.SECONDS))
        val client = requireNotNull(instance)

        assertEquals(
            "state must stay on the account init started with",
            SDKState.SDK_INITIALIZED,
            client.getState(),
        )
        assertSame(client, Wingify.getInstance(accountId, sdkKey))
        assertNull(
            "the mutated account must not resolve to this client",
            Wingify.getInstance(accountId + 1, "mutated-sdk-key"),
        )

        // Guard the deeper half: the client must serve the original account, not the mutated one.
        val serviceContainer = client.createServiceContainer()
        assertEquals(accountId, serviceContainer.getAccountId())
        assertEquals(sdkKey, serviceContainer.getSdkKey())
    }

    // ---------- helpers ----------

    /** Spy builder so init never touches the network. [gate] parks the settings fetch. */
    private fun options(gate: CountDownLatch? = null): WingifyInitOptions {
        val options = WingifyInitOptions()
        options.sdkKey = sdkKey
        options.accountId = accountId
        options.isUsageStatsDisabled = true

        val settings = requireNotNull(
            DummySettingsReader().settingsMap["BASIC_ROLLOUT_SETTINGS"],
        ) { "BASIC_ROLLOUT_SETTINGS missing from DummySettingsReader; the spy would be unstubbed" }
        val builderSpy: WingifyBuilder = spy(WingifyBuilder(options))
        whenever(builderSpy.getSettings(false)).thenAnswer {
            gate?.await(20, TimeUnit.SECONDS)
            settings
        }
        options.wingifyBuilder = builderSpy
        return options
    }

    private fun callback(done: CountDownLatch) = object : IWingifyInitCallback {
        override fun wingifyInitSuccess(wingify: Wingify, message: String) = done.countDown()
        override fun wingifyInitFailed(message: String) = done.countDown()
    }

    private fun initAndAwaitSuccess(options: WingifyInitOptions = options()): Wingify {
        val done = CountDownLatch(1)
        var instance: Wingify? = null
        var failure: String? = null

        Wingify.init(options, object : IWingifyInitCallback {
            override fun wingifyInitSuccess(wingify: Wingify, message: String) {
                instance = wingify
                done.countDown()
            }

            override fun wingifyInitFailed(message: String) {
                failure = message
                done.countDown()
            }
        })

        assertTrue("init never terminated", done.await(10, TimeUnit.SECONDS))
        assertNull("init failed: $failure", failure)
        return requireNotNull(instance) { "init reported success without an instance" }
    }
}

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
import com.wingify.interfaces.IWingifySdkStateListener
import com.wingify.models.user.WingifyInitOptions
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class WingifyInitTest {

    @Before
    fun setUp() {
        Wingify.clearAllInstances()
    }

    /** The client cache is process-wide; other test classes reuse the same account IDs. */
    @After
    fun tearDown() {
        Wingify.clearAllInstances()
    }

    @Test
    fun testInitWithNullSdkKey() {
        val latch = CountDownLatch(1)
        var errorMessage: String? = null
        val states = mutableListOf<SDKState>()

        val options = WingifyInitOptions()
        options.accountId = 12345
        options.sdkKey = null
        options.isUsageStatsDisabled = true
        options.sdkStateListener = IWingifySdkStateListener { state -> states.add(state) }

        Wingify.init(options, object : IWingifyInitCallback {
            override fun wingifyInitSuccess(wingify: Wingify, message: String) {
                latch.countDown()
            }

            override fun wingifyInitFailed(message: String) {
                errorMessage = message
                latch.countDown()
            }
        })

        latch.await(5, TimeUnit.SECONDS)
        assertEquals(
            "SDK key is required to initialize Wingify. Please provide the sdkKey in the options.",
            errorMessage,
        )
        assertEquals(listOf(SDKState.SDK_INITIALIZING, SDKState.SDK_INIT_FAILED), states)
        assertEquals(SDKState.SDK_INIT_FAILED, Wingify.getState(12345, null))
    }

    @Test
    fun testInitWithNullAccountId() {
        val latch = CountDownLatch(1)
        var errorMessage: String? = null

        val options = WingifyInitOptions()
        options.sdkKey = "valid-sdk-key"
        options.accountId = null
        options.isUsageStatsDisabled = true

        Wingify.init(options, object : IWingifyInitCallback {
            override fun wingifyInitSuccess(wingify: Wingify, message: String) {
                latch.countDown()
            }

            override fun wingifyInitFailed(message: String) {
                errorMessage = message
                latch.countDown()
            }
        })

        latch.await(5, TimeUnit.SECONDS)
        assertEquals(
            "Account ID is required to initialize Wingify. Please provide the accountId in the options.",
            errorMessage,
        )
    }

    @Test
    fun testInitWithValidOptions() {
        val latch = CountDownLatch(1)
        var successMessage: String? = null
        var wingifyInstance: Wingify? = null
        val states = mutableListOf<SDKState>()

        val options = WingifyInitOptions()
        options.sdkKey = "valid-sdk-key"
        options.accountId = 12345
        options.isUsageStatsDisabled = true
        setupSpySettings(options)
        options.sdkStateListener = IWingifySdkStateListener { state -> states.add(state) }

        Wingify.init(options, object : IWingifyInitCallback {
            override fun wingifyInitSuccess(wingify: Wingify, message: String) {
                wingifyInstance = wingify
                successMessage = message
                latch.countDown()
            }

            override fun wingifyInitFailed(message: String) {
                latch.countDown()
            }
        })

        assertTrue("init never terminated", latch.await(5, TimeUnit.SECONDS))
        assertNotNull(wingifyInstance)
        assertEquals("Wingify initialized successfully", successMessage)
        assertEquals(listOf(SDKState.SDK_INITIALIZING, SDKState.SDK_INITIALIZED), states)
    }

    /**
     * A throwing listener must not be reported to the caller as an init failure, and must not
     * wedge the account: a later init for the same account still succeeds and returns the cache.
     * The synchronous SDK_INITIALIZING throw also proves it does not escape init(): this call runs on
     * the test thread, so an escaping throw would fail the test outright.
     */
    @Test
    fun testThrowingStateListenerStillInitializes() {
        val latch = CountDownLatch(1)
        var successMessage: String? = null
        var failureMessage: String? = null

        val options = WingifyInitOptions()
        options.sdkKey = "valid-sdk-key"
        options.accountId = 12345
        options.isUsageStatsDisabled = true
        setupSpySettings(options)
        options.sdkStateListener = IWingifySdkStateListener { throw IllegalStateException("boom") }

        Wingify.init(options, object : IWingifyInitCallback {
            override fun wingifyInitSuccess(wingify: Wingify, message: String) {
                successMessage = message
                latch.countDown()
            }

            override fun wingifyInitFailed(message: String) {
                failureMessage = message
                latch.countDown()
            }
        })

        assertTrue("init never terminated", latch.await(5, TimeUnit.SECONDS))
        assertNull("a listener throw must not be reported as an init failure", failureMessage)
        assertEquals("Wingify initialized successfully", successMessage)

        // Not wedged: init again on the same account and expect the cached instance.
        val retryLatch = CountDownLatch(1)
        var retryInstance: Wingify? = null
        val retryOptions = WingifyInitOptions()
        retryOptions.sdkKey = "valid-sdk-key"
        retryOptions.accountId = 12345
        retryOptions.isUsageStatsDisabled = true
        setupSpySettings(retryOptions)
        Wingify.init(retryOptions, object : IWingifyInitCallback {
            override fun wingifyInitSuccess(wingify: Wingify, message: String) {
                retryInstance = wingify
                retryLatch.countDown()
            }

            override fun wingifyInitFailed(message: String) {
                retryLatch.countDown()
            }
        })

        assertTrue(
            "account wedged: re-init never returned after a listener throw",
            retryLatch.await(5, TimeUnit.SECONDS),
        )
        assertNotNull("re-init after a listener throw returned no instance", retryInstance)
    }

    /**
     * A failed init must not leave a polling thread behind: polling is started only after the
     * client is usable, so a settings-less init never begins one.
     */
    @Test
    fun testInitFailsWhenSettingsCannotBeLoaded() {
        val latch = CountDownLatch(1)
        var errorMessage: String? = null
        var succeeded = false

        val options = WingifyInitOptions()
        options.sdkKey = "valid-sdk-key"
        options.accountId = 12345
        // Set so a poller would start if init wrongly began one before the settings fetch.
        options.pollInterval = 1000
        options.isUsageStatsDisabled = true
        val builder = spy(WingifyBuilder(options))
        whenever(builder.getSettings(false)).thenReturn(null)
        options.wingifyBuilder = builder

        Wingify.init(options, object : IWingifyInitCallback {
            override fun wingifyInitSuccess(wingify: Wingify, message: String) {
                succeeded = true
                latch.countDown()
            }

            override fun wingifyInitFailed(message: String) {
                errorMessage = message
                latch.countDown()
            }
        })

        latch.await(5, TimeUnit.SECONDS)
        assertFalse(succeeded)
        assertEquals(
            "Wingify initialization failed for account 12345_valid-sdk-key: settings could not be loaded",
            errorMessage,
        )
        assertNull(Wingify.getInstance(12345, "valid-sdk-key"))
        assertEquals(SDKState.SDK_INIT_FAILED, Wingify.getState(12345, "valid-sdk-key"))
        verify(builder, never()).initPolling()
    }

    /**
     * A duplicate init while the first is still fetching must not leave the caller waiting: the
     * second call reports an explicit failure, and the first still completes normally.
     */
    @Test
    fun testDuplicateInitWhileInFlightFailsSecondCaller() {
        val gate = CountDownLatch(1)
        val firstDone = CountDownLatch(1)
        var firstFailure: String? = null
        var firstInstance: Wingify? = null

        val options = WingifyInitOptions()
        options.sdkKey = "valid-sdk-key"
        options.accountId = 12345
        options.isUsageStatsDisabled = true
        setupGatedSettings(options, gate)

        Wingify.init(options, object : IWingifyInitCallback {
            override fun wingifyInitSuccess(wingify: Wingify, message: String) {
                firstInstance = wingify
                firstDone.countDown()
            }

            override fun wingifyInitFailed(message: String) {
                firstFailure = message
                firstDone.countDown()
            }
        })

        // Parked in the settings fetch, so the account is SDK_INITIALIZING and the cache is empty.
        assertEquals(SDKState.SDK_INITIALIZING, Wingify.getState(12345, "valid-sdk-key"))

        val secondDone = CountDownLatch(1)
        var secondFailure: String? = null
        val secondOptions = WingifyInitOptions()
        secondOptions.sdkKey = "valid-sdk-key"
        secondOptions.accountId = 12345
        secondOptions.isUsageStatsDisabled = true
        Wingify.init(secondOptions, object : IWingifyInitCallback {
            override fun wingifyInitSuccess(wingify: Wingify, message: String) = secondDone.countDown()

            override fun wingifyInitFailed(message: String) {
                secondFailure = message
                secondDone.countDown()
            }
        })

        assertTrue(
            "a duplicate init must answer the caller instead of hanging",
            secondDone.await(5, TimeUnit.SECONDS),
        )
        assertEquals(
            "Wingify initialization is already in progress for account 12345_valid-sdk-key",
            secondFailure,
        )

        gate.countDown()
        assertTrue("the first init must still finish", firstDone.await(5, TimeUnit.SECONDS))
        assertNull("the duplicate call must not fail the in-flight init", firstFailure)
        assertNotNull(firstInstance)
    }

    /** A throwing success callback must not be reported a second time as a failure. */
    @Test
    fun testThrowingInitCallbackDoesNotReportFailure() {
        val latch = CountDownLatch(1)
        var failureMessage: String? = null

        val options = WingifyInitOptions()
        options.sdkKey = "valid-sdk-key"
        options.accountId = 12345
        options.isUsageStatsDisabled = true
        setupSpySettings(options)

        Wingify.init(options, object : IWingifyInitCallback {
            override fun wingifyInitSuccess(wingify: Wingify, message: String) {
                latch.countDown()
                throw IllegalStateException("boom")
            }

            override fun wingifyInitFailed(message: String) {
                failureMessage = message
            }
        })

        assertTrue("init never terminated", latch.await(5, TimeUnit.SECONDS))
        // Give a wrongly-caught throw the chance to surface as a second callback.
        Thread.sleep(200)
        assertNull("a throwing success callback must not also report failure", failureMessage)
        assertEquals(SDKState.SDK_INITIALIZED, Wingify.getState(12345, "valid-sdk-key"))
        assertNotNull(Wingify.getInstance(12345, "valid-sdk-key"))
    }

    @Test
    fun testGetInstanceReturnsSameAccount() {
        val options = WingifyInitOptions()
        options.sdkKey = "valid-sdk-key"
        options.accountId = 12345
        options.isUsageStatsDisabled = true
        setupSpySettings(options)

        val latch = CountDownLatch(1)
        Wingify.init(options, object : IWingifyInitCallback {
            override fun wingifyInitSuccess(wingify: Wingify, message: String) {
                latch.countDown()
            }

            override fun wingifyInitFailed(message: String) {
                latch.countDown()
            }
        })
        latch.await(5, TimeUnit.SECONDS)

        val cached = Wingify.getInstance(12345, "valid-sdk-key")
        assertNotNull(cached)
    }

    private fun setupSpySettings(wingifyInitOptions: WingifyInitOptions) {
        val settingsReader = DummySettingsReader()
        val settingsMap = settingsReader.settingsMap
        val settings = settingsMap["BASIC_ROLLOUT_SETTINGS"]

        val wingifyBuilder = WingifyBuilder(wingifyInitOptions)
        val wingifyBuilderSpy: WingifyBuilder = spy(wingifyBuilder)
        settings?.let {
            whenever(wingifyBuilderSpy.getSettings(false)).thenReturn(settings)
        }
        wingifyInitOptions.wingifyBuilder = wingifyBuilderSpy
    }

    /** Same spy, but the settings fetch parks on [gate] so init stays in flight. */
    private fun setupGatedSettings(wingifyInitOptions: WingifyInitOptions, gate: CountDownLatch) {
        val settings = requireNotNull(
            DummySettingsReader().settingsMap["BASIC_ROLLOUT_SETTINGS"],
        ) { "BASIC_ROLLOUT_SETTINGS missing from DummySettingsReader" }

        val wingifyBuilderSpy: WingifyBuilder = spy(WingifyBuilder(wingifyInitOptions))
        whenever(wingifyBuilderSpy.getSettings(false)).thenAnswer {
            gate.await(20, TimeUnit.SECONDS)
            settings
        }
        wingifyInitOptions.wingifyBuilder = wingifyBuilderSpy
    }
}

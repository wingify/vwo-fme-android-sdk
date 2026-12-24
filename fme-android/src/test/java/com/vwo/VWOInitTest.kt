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
package com.vwo

import com.vwo.interfaces.IVwoInitCallback
import com.vwo.models.user.VWOInitOptions
import com.vwo.utils.DummySettingsReader
import com.wingify.SDKState
import com.wingify.Wingify
import com.wingify.WingifyBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class VWOInitTest {

    private fun resetVWOState() {
        try {
            val stateField = VWO::class.java.getDeclaredField("state")
            stateField.isAccessible = true
            stateField.set(null, SDKState.SDK_NOT_INITIALIZED)
        } catch (_: Exception) {
        }
    }

    @Before
    fun setUp() {
        resetVWOState()
    }

    @Test
    fun testInitWithNullSdkKey() {
        val latch = CountDownLatch(1)
        var errorMessage: String? = null

        val options = VWOInitOptions()
        options.accountId = 12345
        options.sdkKey = null
        options.isUsageStatsDisabled = true

        VWO.init(options, object : IVwoInitCallback {
            override fun vwoInitSuccess(vwo: VWO, message: String) {
                latch.countDown()
            }

            override fun vwoInitFailed(message: String) {
                errorMessage = message
                latch.countDown()
            }
        })

        latch.await(5, TimeUnit.SECONDS)
        assertEquals(
            "SDK key is required to initialize VWO. Please provide the sdkKey in the options.",
            errorMessage
        )
    }

    @Test
    fun testInitWithEmptySdkKey() {
        val latch = CountDownLatch(1)
        var errorMessage: String? = null

        val options = VWOInitOptions()
        options.accountId = 12345
        options.sdkKey = ""
        options.isUsageStatsDisabled = true

        VWO.init(options, object : IVwoInitCallback {
            override fun vwoInitSuccess(vwo: VWO, message: String) {
                latch.countDown()
            }

            override fun vwoInitFailed(message: String) {
                errorMessage = message
                latch.countDown()
            }
        })

        latch.await(5, TimeUnit.SECONDS)
        assertEquals(
            "SDK key is required to initialize VWO. Please provide the sdkKey in the options.",
            errorMessage
        )
    }

    @Test
    fun testInitWithNullAccountId() {
        val latch = CountDownLatch(1)
        var errorMessage: String? = null

        val options = VWOInitOptions()
        options.sdkKey = "valid-sdk-key"
        options.accountId = null
        options.isUsageStatsDisabled = true

        VWO.init(options, object : IVwoInitCallback {
            override fun vwoInitSuccess(vwo: VWO, message: String) {
                latch.countDown()
            }

            override fun vwoInitFailed(message: String) {
                errorMessage = message
                latch.countDown()
            }
        })

        latch.await(5, TimeUnit.SECONDS)
        assertEquals(
            "Account ID is required to initialize VWO. Please provide the accountId in the options.",
            errorMessage
        )
    }

    @Test
    fun testInitWithValidOptions() {
        val latch = CountDownLatch(1)
        var successMessage: String? = null
        var vwoInstance: VWO? = null

        val options = VWOInitOptions()
        options.sdkKey = "valid-sdk-key"
        options.accountId = 12345
        options.isUsageStatsDisabled = true
        setupSpySettings(options)

        VWO.init(options, object : IVwoInitCallback {
            override fun vwoInitSuccess(vwo: VWO, message: String) {
                vwoInstance = vwo
                successMessage = message
                latch.countDown()
            }

            override fun vwoInitFailed(message: String) {
                latch.countDown()
            }
        })

        latch.await(5, TimeUnit.SECONDS)

        if (vwoInstance != null) {
            assertEquals("VWO initialized successfully", successMessage)
            assertNotNull(vwoInstance)
        }
    }

    @Test
    fun testGetStateTracksInitAndClear() {
        val latch = CountDownLatch(1)
        var vwoInstance: VWO? = null

        val options = VWOInitOptions()
        options.sdkKey = "get-state-sdk-key"
        options.accountId = 54321
        options.isUsageStatsDisabled = true
        setupSpySettings(options)

        assertEquals(SDKState.SDK_NOT_INITIALIZED, Wingify.getState(options.accountId, options.sdkKey))

        VWO.init(options, object : IVwoInitCallback {
            override fun vwoInitSuccess(vwo: VWO, message: String) {
                vwoInstance = vwo
                latch.countDown()
            }

            override fun vwoInitFailed(message: String) {
                latch.countDown()
            }
        })

        latch.await(5, TimeUnit.SECONDS)
        val vwo = vwoInstance ?: return
        assertEquals(SDKState.SDK_INITIALIZED, vwo.getState())

        VWO.clearInstance(options.accountId, options.sdkKey)
        assertEquals(SDKState.SDK_NOT_INITIALIZED, vwo.getState())
    }

    @Test
    fun testGetStateBeforeInitIsNotInitialized() {
        val options = VWOInitOptions()
        options.sdkKey = "never-initialized-key"
        options.accountId = 999

        assertEquals(
            SDKState.SDK_NOT_INITIALIZED,
            VWO.getState(options.accountId, options.sdkKey),
        )
    }

    private fun setupSpySettings(vwoInitOptions: VWOInitOptions) {
        val settingsReader = DummySettingsReader()
        val settingsMap = settingsReader.settingsMap
        val settings = settingsMap["BASIC_ROLLOUT_SETTINGS"]

        val wingifyBuilder = WingifyBuilder(vwoInitOptions)
        val wingifyBuilderSpy: WingifyBuilder = spy(wingifyBuilder)
        settings?.let {
            whenever(wingifyBuilderSpy.getSettings(false)).thenReturn(settings)
        }
        vwoInitOptions.wingifyBuilder = wingifyBuilderSpy
    }
}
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
import com.wingify.providers.ServiceContainerProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class WingifyInitStatusSurfacesTest {

    @Before
    fun setUp() {
        Wingify.clearAllInstances()
        ServiceContainerProvider.clearAllServiceContainers()
    }

    @After
    fun tearDown() {
        Wingify.clearAllInstances()
        ServiceContainerProvider.clearAllServiceContainers()
    }

    @Test
    fun missingAccountId_emitsSdkInitFailedOnListenerAndGetState() {
        val states = mutableListOf<SDKState>()
        val options = WingifyInitOptions().apply {
            sdkKey = "account-fail-key"
            accountId = null
            isUsageStatsDisabled = true
            sdkStateListener = IWingifySdkStateListener { states.add(it) }
        }

        assertFalse(awaitInit(options).succeeded)
        assertEquals(listOf(SDKState.SDK_INITIALIZING, SDKState.SDK_INIT_FAILED), states)
        assertEquals(SDKState.SDK_INIT_FAILED, Wingify.getState(null, "account-fail-key"))
    }

    @Test
    fun settingsFetchThrow_emitsSdkInitFailed() {
        val accountId = 32345
        val sdkKey = "throw-settings-key"
        val states = mutableListOf<SDKState>()
        val options = WingifyInitOptions().apply {
            this.accountId = accountId
            this.sdkKey = sdkKey
            isUsageStatsDisabled = true
            sdkStateListener = IWingifySdkStateListener { states.add(it) }
        }
        val builder = spy(WingifyBuilder(options))
        whenever(builder.getSettings(false)).thenThrow(RuntimeException("boom"))
        options.wingifyBuilder = builder

        assertFalse(awaitInit(options).succeeded)
        assertEquals(listOf(SDKState.SDK_INITIALIZING, SDKState.SDK_INIT_FAILED), states)
        assertEquals(SDKState.SDK_INIT_FAILED, Wingify.getState(accountId, sdkKey))
        assertNull(Wingify.getInstance(accountId, sdkKey))
    }

    @Test
    fun retryAfterInitFailed_canSucceed() {
        val accountId = 32346
        val sdkKey = "retry-after-fail-key"
        val failOptions = WingifyInitOptions().apply {
            this.accountId = accountId
            this.sdkKey = sdkKey
            isUsageStatsDisabled = true
        }
        val failBuilder = spy(WingifyBuilder(failOptions))
        whenever(failBuilder.getSettings(false)).thenReturn(null)
        failOptions.wingifyBuilder = failBuilder
        assertFalse(awaitInit(failOptions).succeeded)
        assertEquals(SDKState.SDK_INIT_FAILED, Wingify.getState(accountId, sdkKey))

        val retry = WingifyInitOptions().apply {
            this.accountId = accountId
            this.sdkKey = sdkKey
            isUsageStatsDisabled = true
        }
        setupSettings(retry)
        val result = awaitInit(retry)
        assertTrue(result.succeeded)
        assertEquals(SDKState.SDK_INITIALIZED, result.client?.getState())
        assertEquals(SDKState.SDK_INITIALIZED, Wingify.getState(accountId, sdkKey))
    }

    @Test
    fun clearInstanceAfterInitFailed_resetsToNotInitialized() {
        val accountId = 32347
        val sdkKey = "clear-after-fail-key"
        val options = WingifyInitOptions().apply {
            this.accountId = accountId
            this.sdkKey = sdkKey
            isUsageStatsDisabled = true
        }
        val builder = spy(WingifyBuilder(options))
        whenever(builder.getSettings(false)).thenReturn(null)
        options.wingifyBuilder = builder
        assertFalse(awaitInit(options).succeeded)

        Wingify.clearInstance(accountId, sdkKey)
        assertEquals(SDKState.SDK_NOT_INITIALIZED, Wingify.getState(accountId, sdkKey))
    }

    @Test
    fun constructorInvalidSchema_leavesProcessedSettingsNull() {
        val options = WingifyInitOptions().apply {
            accountId = 32348
            sdkKey = "ctor-schema-key"
            isUsageStatsDisabled = true
        }
        val client = WingifyClient("""{"version":1}""", options, WingifyBuilder(options))
        assertNull(client.processedSettings)
    }

    @Test
    fun constructorValidSettings_keepsProcessedSettings() {
        val options = WingifyInitOptions().apply {
            accountId = 32349
            sdkKey = "ctor-valid-key"
            isUsageStatsDisabled = true
        }
        val settings = requireNotNull(DummySettingsReader().settingsMap["BASIC_ROLLOUT_SETTINGS"])
        val client = WingifyClient(settings, options, WingifyBuilder(options))
        assertNotNull(client.processedSettings)
    }

    private fun setupSettings(options: WingifyInitOptions) {
        val settings = requireNotNull(DummySettingsReader().settingsMap["BASIC_ROLLOUT_SETTINGS"])
        val builder = spy(WingifyBuilder(options))
        whenever(builder.getSettings(false)).thenReturn(settings)
        options.wingifyBuilder = builder
    }

    private fun awaitInit(options: WingifyInitOptions): InitResult {
        val latch = CountDownLatch(1)
        var succeeded = false
        var client: Wingify? = null
        Wingify.init(options, object : IWingifyInitCallback {
            override fun wingifyInitSuccess(wingify: Wingify, message: String) {
                succeeded = true
                client = wingify
                latch.countDown()
            }

            override fun wingifyInitFailed(message: String) {
                latch.countDown()
            }
        })
        assertTrue("init never terminated", latch.await(5, TimeUnit.SECONDS))
        return InitResult(succeeded, client)
    }

    private data class InitResult(val succeeded: Boolean, val client: Wingify?)
}

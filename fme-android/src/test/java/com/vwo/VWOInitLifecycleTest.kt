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
import com.wingify.interfaces.IWingifySdkStateListener
import com.wingify.providers.ServiceContainerProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class VWOInitLifecycleTest {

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
    fun missingSdkKey_reportsSdkInitFailedOnVwoGetState() {
        val states = mutableListOf<SDKState>()
        val options = VWOInitOptions().apply {
            accountId = 42345
            sdkKey = null
            isUsageStatsDisabled = true
            sdkStateListener = IWingifySdkStateListener { states.add(it) }
        }

        assertFalse(awaitInit(options).succeeded)
        assertEquals(listOf(SDKState.SDK_INITIALIZING, SDKState.SDK_INIT_FAILED), states)
        assertEquals(SDKState.SDK_INIT_FAILED, VWO.getState(42345, null))
        assertEquals(SDKState.SDK_INIT_FAILED, Wingify.getState(42345, null))
    }

    @Test
    fun panicAtInit_reportsTurnedOffOnInstanceAndStaticGetState() {
        val accountId = 42346
        val sdkKey = "vwo-panic-key"
        val states = mutableListOf<SDKState>()
        val options = VWOInitOptions().apply {
            this.accountId = accountId
            this.sdkKey = sdkKey
            isUsageStatsDisabled = true
            sdkStateListener = IWingifySdkStateListener { states.add(it) }
        }
        val raw = requireNotNull(DummySettingsReader().settingsMap["BASIC_ROLLOUT_SETTINGS"])
        val settings = raw.trim().removeSuffix("}") + ",\"sdkMetaInfo\":{\"panic\":1000}}"
        val builder = spy(WingifyBuilder(options))
        whenever(builder.getSettings(false)).thenReturn(settings)
        options.wingifyBuilder = builder

        val result = awaitInit(options)
        val client = requireNotNull(result.client)
        assertTrue(result.succeeded)
        assertEquals(listOf(SDKState.SDK_INITIALIZING, SDKState.SDK_TURNED_OFF), states)
        assertEquals(SDKState.SDK_TURNED_OFF, client.getState())
        assertEquals(SDKState.SDK_TURNED_OFF, VWO.getState(accountId, sdkKey))
    }

    private fun awaitInit(options: VWOInitOptions): InitResult {
        val latch = CountDownLatch(1)
        var succeeded = false
        var client: VWO? = null
        VWO.init(options, object : IVwoInitCallback {
            override fun vwoInitSuccess(vwo: VWO, message: String) {
                succeeded = true
                client = vwo
                latch.countDown()
            }

            override fun vwoInitFailed(message: String) {
                latch.countDown()
            }
        })
        assertTrue("init never terminated", latch.await(5, TimeUnit.SECONDS))
        return InitResult(succeeded, client)
    }

    private data class InitResult(val succeeded: Boolean, val client: VWO?)
}

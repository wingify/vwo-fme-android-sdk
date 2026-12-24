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
import com.vwo.utils.DummySettingsReader
import com.wingify.interfaces.IWingifyInitCallback
import com.wingify.interfaces.IWingifySdkStateListener
import com.wingify.interfaces.logger.LogTransport
import com.wingify.models.user.WingifyInitOptions
import com.wingify.providers.ServiceContainerProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class WingifyInitLifecycleTest {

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
    fun invalidSchema_emitsInitFailedAndDoesNotStartPolling() {
        val accountId = 22345
        val sdkKey = "schema-fail-key"
        val states = mutableListOf<SDKState>()
        val logs = CopyOnWriteArrayList<String>()
        val options = options(accountId, sdkKey, states = states)
        options.pollInterval = 1000
        options.logger = capturingLogger(logs)
        val builder = spy(WingifyBuilder(options))
        whenever(builder.getSettings(false)).thenReturn("""{"version":1}""")
        options.wingifyBuilder = builder

        val result = awaitInit(options)

        assertFalse(result.succeeded)
        assertEquals(listOf(SDKState.SDK_INITIALIZING, SDKState.SDK_INIT_FAILED), states)
        assertEquals(SDKState.SDK_INIT_FAILED, Wingify.getState(accountId, sdkKey))
        assertNull(Wingify.getInstance(accountId, sdkKey))
        verify(builder, never()).initPolling()
        assertTrue(
            "failed init must not log CLIENT_INITIALIZED: $logs",
            logs.none { it.contains("Client initialized") },
        )
    }

    @Test
    fun panicAtInit_emitsTurnedOffAndReturnsClient() {
        val accountId = 22347
        val sdkKey = "panic-init-key"
        val states = mutableListOf<SDKState>()
        val options = options(accountId, sdkKey, states = states)
        setupSettings(options, withPanic = true)

        val result = awaitInit(options)
        val client = requireNotNull(result.client)

        assertTrue(result.succeeded)
        assertEquals(listOf(SDKState.SDK_INITIALIZING, SDKState.SDK_TURNED_OFF), states)
        assertEquals(SDKState.SDK_TURNED_OFF, Wingify.getState(accountId, sdkKey))
        assertEquals(SDKState.SDK_TURNED_OFF, client.getState())
        assertTrue(client.createServiceContainer().panicManager.isPanicActive())
    }

    @Test
    fun panicLatchAfterInit_emitsTurnedOffThenInitialized() {
        val accountId = 22348
        val sdkKey = "panic-latch-key"
        val states = mutableListOf<SDKState>()
        val options = options(accountId, sdkKey, states = states)
        setupSettings(options)

        val client = requireNotNull(awaitInit(options).client)
        assertEquals(SDKState.SDK_INITIALIZED, client.getState())

        client.createServiceContainer().panicManager
            .applyResponseControl("""{"panicMode":2000000001}""")
        assertEquals(SDKState.SDK_TURNED_OFF, client.getState())
        assertTrue(states.contains(SDKState.SDK_TURNED_OFF))

        client.createServiceContainer().panicManager.applyResponseControl("{}")
        assertEquals(SDKState.SDK_INITIALIZED, client.getState())
    }

    @Test
    fun pollingInvalidSchema_doesNotChangeStatusToInitFailed() {
        val accountId = 22349
        val sdkKey = "poll-schema-key"
        val states = mutableListOf<SDKState>()
        val options = options(accountId, sdkKey, states = states)
        setupSettings(options)

        val client = requireNotNull(awaitInit(options).client)
        assertEquals(SDKState.SDK_INITIALIZED, client.getState())

        assertFalse(client.updateSettings("""{"version":1}"""))
        assertEquals(SDKState.SDK_INITIALIZED, client.getState())
        assertFalse(states.contains(SDKState.SDK_INIT_FAILED))
    }

    @Test
    fun reInitWhileTurnedOff_replaysTurnedOff() {
        val accountId = 22350
        val sdkKey = "panic-reinit-key"
        val options = options(accountId, sdkKey)
        setupSettings(options, withPanic = true)
        val first = awaitInit(options)
        assertEquals(SDKState.SDK_TURNED_OFF, first.client?.getState())

        val replayed = mutableListOf<SDKState>()
        val retry = options(accountId, sdkKey, states = replayed)
        val second = awaitInit(retry)

        assertTrue(second.succeeded)
        assertEquals(first.client, second.client)
        assertEquals(listOf(SDKState.SDK_TURNED_OFF), replayed)
    }

    private fun options(
        accountId: Int,
        sdkKey: String,
        builder: WingifyBuilder? = null,
        states: MutableList<SDKState>? = null,
    ): WingifyInitOptions {
        val options = WingifyInitOptions()
        options.accountId = accountId
        options.sdkKey = sdkKey
        options.isUsageStatsDisabled = true
        if (builder != null) options.wingifyBuilder = builder
        if (states != null) {
            options.sdkStateListener = IWingifySdkStateListener { states.add(it) }
        }
        return options
    }

    private fun setupSettings(options: WingifyInitOptions, withPanic: Boolean = false) {
        val raw = requireNotNull(DummySettingsReader().settingsMap["BASIC_ROLLOUT_SETTINGS"])
        val settings = if (withPanic) {
            raw.trim().removeSuffix("}") + ",\"sdkMetaInfo\":{\"panic\":1000}}"
        } else {
            raw
        }
        val builder = spy(WingifyBuilder(options))
        whenever(builder.getSettings(false)).thenReturn(settings)
        options.wingifyBuilder = builder
    }

    private fun capturingLogger(logs: MutableList<String>): MutableMap<String, Any> {
        val transport = mutableMapOf<String, Any>(
            "defaultTransport" to object : LogTransport {
                override fun log(level: LogLevelEnum, message: String?) {
                    if (message != null) logs.add(message)
                }
            },
        )
        return mutableMapOf(
            "level" to "DEBUG",
            "transports" to listOf(transport),
        )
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

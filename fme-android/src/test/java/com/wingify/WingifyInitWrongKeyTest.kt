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
import com.wingify.interfaces.IWingifyInitCallback
import com.wingify.interfaces.IWingifySdkStateListener
import com.wingify.interfaces.logger.LogTransport
import com.wingify.interfaces.networking.NetworkClientInterface
import com.wingify.models.user.WingifyInitOptions
import com.wingify.packages.network_layer.models.RequestModel
import com.wingify.packages.network_layer.models.ResponseModel
import com.wingify.providers.ServiceContainerProvider
import com.wingify.providers.StorageProvider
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A rejected credential must end init as `SDK_INIT_FAILED` with no client cached, so the caller
 * can retry. Drives the real [com.wingify.services.SettingsManager] so the 401 travels the
 * production path (network → settings → init) instead of a stubbed builder.
 */
class WingifyInitWrongKeyTest {

    private val accountId = 523_001
    private val sdkKey = "wrong-key"

    @Before
    fun setUp() {
        Wingify.clearAllInstances()
        ServiceContainerProvider.clearAllServiceContainers()
        StorageProvider.settingsStore = null
    }

    @After
    fun tearDown() {
        Wingify.clearAllInstances()
        ServiceContainerProvider.clearAllServiceContainers()
        StorageProvider.settingsStore = null
    }

    @Test
    fun rejectedCredentials_reportInitFailedAndCacheNoInstance() {
        val states = mutableListOf<SDKState>()
        val logs = CopyOnWriteArrayList<String>()
        val options = options(states, logs)
        val builder = spy(WingifyBuilder(options))
        options.wingifyBuilder = builder

        val result = awaitInit(options)

        assertFalse("a 401 must not be reported as success", result.succeeded)
        assertEquals(listOf(SDKState.SDK_INITIALIZING, SDKState.SDK_INIT_FAILED), states)
        assertEquals(SDKState.SDK_INIT_FAILED, Wingify.getState(accountId, sdkKey))
        assertNull("a failed init must not cache a client", Wingify.getInstance(accountId, sdkKey))
        verify(builder, never()).initPolling()
        // Proves the failure came from the settings fetch, not from credential validation.
        assertTrue(
            "expected the settings-fetch failure message, got: ${result.failure}",
            result.failure.orEmpty().contains("settings could not be loaded"),
        )
        assertTrue(
            "a failed init must not log the client as initialized: $logs",
            logs.none { it.contains("Client initialized") },
        )
    }

    private fun options(
        states: MutableList<SDKState>,
        logs: MutableList<String>,
    ): WingifyInitOptions {
        val options = WingifyInitOptions().apply {
            this.accountId = this@WingifyInitWrongKeyTest.accountId
            this.sdkKey = this@WingifyInitWrongKeyTest.sdkKey
            isUsageStatsDisabled = true
            sdkStateListener = IWingifySdkStateListener { states.add(it) }
            logger = capturingLogger(logs)
            networkClientInterface = rejectingClient()
        }
        return options
    }

    /** Answers the settings GET with the 401 a wrong key returns. */
    private fun rejectingClient() = object : NetworkClientInterface {
        override fun GET(request: RequestModel, serviceContainer: ServiceContainer?): ResponseModel {
            return ResponseModel().apply {
                statusCode = 401
                error = Exception("Unauthorized")
                data = null
            }
        }

        override fun POST(request: RequestModel, serviceContainer: ServiceContainer?): ResponseModel {
            return ResponseModel().apply { statusCode = 200; data = "{}" }
        }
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
        var failure: String? = null
        Wingify.init(options, object : IWingifyInitCallback {
            override fun wingifyInitSuccess(wingify: Wingify, message: String) {
                succeeded = true
                latch.countDown()
            }

            override fun wingifyInitFailed(message: String) {
                failure = message
                latch.countDown()
            }
        })
        assertTrue("init never terminated", latch.await(10, TimeUnit.SECONDS))
        return InitResult(succeeded, failure)
    }

    private data class InitResult(val succeeded: Boolean, val failure: String?)
}

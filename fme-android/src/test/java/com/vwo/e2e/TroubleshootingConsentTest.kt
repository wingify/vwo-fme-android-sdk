/**
 * Copyright 2024-2026 Wingify Software Pvt. Ltd.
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
package com.vwo.e2e

import com.vwo.VWO
import com.vwo.interfaces.IVwoInitCallback
import com.vwo.models.user.VWOInitOptions
import com.vwo.models.user.VWOUserContext
import com.vwo.utils.DummySettingsReader
import com.wingify.ServiceContainer
import com.wingify.WingifyBuilder
import com.wingify.enums.EventEnum
import com.wingify.interfaces.networking.NetworkClientInterface
import com.wingify.models.TroubleshootingConfiguration
import com.wingify.packages.network_layer.manager.NetworkManager
import com.wingify.packages.network_layer.models.RequestModel
import com.wingify.packages.network_layer.models.ResponseModel
import com.wingify.providers.ServiceContainerProvider
import com.wingify.utils.ConsentGuard
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * TTS-4341: denied consent must not upload `API_CALLED` while troubleshooting is on.
 */
class TroubleshootingConsentTest {

    private val sdkKey = "sdk-key"
    private val accountId = 123456
    private lateinit var vwo: VWO

    @Before
    fun setup() {
        ConsentGuard.clearWipedUserIds()
        VWO.clearAllInstances()
        ServiceContainerProvider.clearAllServiceContainers()
    }

    @After
    fun teardown() {
        VWO.clearAllInstances()
        ServiceContainerProvider.clearAllServiceContainers()
    }

    @Test
    fun deniedTrackEventAndSetAttributeDoNotUploadApiCalled() {
        initVwo()
        enableTroubleshooting()
        val posts = CopyOnWriteArrayList<RequestModel>()
        val posted = CountDownLatch(1)
        val previousClient = NetworkManager.client
        NetworkManager.attachClient(capturingClient(posts, posted))
        try {
            val denied = VWOUserContext().apply {
                id = "denied-user"
                hasConsented = false
            }

            val trackResult = vwo.trackEvent("custom1", denied)
            vwo.setAttribute(mapOf("plan" to "premium"), denied)

            assertEquals(false, trackResult["custom1"])
            assertFalse(posted.await(2, TimeUnit.SECONDS))
            assertTrue(uploadedApiCalled(posts).isEmpty())
        } finally {
            NetworkManager.attachClient(previousClient)
        }
    }

    @Test
    fun consentedTrackEventStillUploadsApiCalled() {
        initVwo()
        enableTroubleshooting()
        val posts = CopyOnWriteArrayList<RequestModel>()
        val posted = CountDownLatch(1)
        val previousClient = NetworkManager.client
        NetworkManager.attachClient(capturingClient(posts, posted))
        try {
            vwo.trackEvent("custom1", VWOUserContext().apply { id = "user-1" })

            assertTrue(posted.await(2, TimeUnit.SECONDS))
            assertTrue(uploadedApiCalled(posts).any { it.contains("trackEvent") })
        } finally {
            NetworkManager.attachClient(previousClient)
        }
    }

    private fun enableTroubleshooting() {
        val settings = ServiceContainerProvider.getServiceContainer(accountId, sdkKey)?.getSettings()
        settings?.troubleshooting = TroubleshootingConfiguration().apply { isEnabled = true }
    }

    private fun capturingClient(
        posts: MutableList<RequestModel>,
        posted: CountDownLatch,
    ): NetworkClientInterface {
        return object : NetworkClientInterface {
            override fun GET(request: RequestModel, serviceContainer: ServiceContainer?): ResponseModel {
                return ResponseModel()
            }

            override fun POST(request: RequestModel, serviceContainer: ServiceContainer?): ResponseModel {
                posts.add(request)
                if (uploadedApiCalled(posts).isNotEmpty()) posted.countDown()
                return ResponseModel().apply {
                    statusCode = 200
                    data = """{"d":{}}"""
                }
            }
        }
    }

    private fun uploadedApiCalled(posts: List<RequestModel>): List<String> {
        val debuggerEvent = EventEnum.VWO_DEBUGGER_EVENT.value
        return posts
            .filter { it.eventName == debuggerEvent || it.query?.get("en") == debuggerEvent }
            .map { it.body.toString() }
            .filter { it.contains("API_CALLED") }
    }

    private fun initVwo() {
        val options = VWOInitOptions().apply {
            sdkKey = this@TroubleshootingConsentTest.sdkKey
            accountId = this@TroubleshootingConsentTest.accountId
            isUsageStatsDisabled = true
        }
        val settings = DummySettingsReader().settingsMap["BASIC_ROLLOUT_SETTINGS"]
        val builderSpy = spy(WingifyBuilder(options))
        settings?.let { whenever(builderSpy.getSettings(false)).thenReturn(it) }
        options.wingifyBuilder = builderSpy

        val latch = CountDownLatch(1)
        VWO.init(options, object : IVwoInitCallback {
            override fun vwoInitSuccess(vwo: VWO, message: String) {
                this@TroubleshootingConsentTest.vwo = vwo
                latch.countDown()
            }

            override fun vwoInitFailed(message: String) {
                latch.countDown()
            }
        })
        latch.await(10, TimeUnit.SECONDS)
        assertTrue("VWO should initialize", ::vwo.isInitialized)
    }
}

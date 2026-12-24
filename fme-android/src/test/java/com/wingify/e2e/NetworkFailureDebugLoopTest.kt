/*
 * Copyright (c) 2024-2026 Wingify Software Pvt. Ltd.
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 *
 */

package com.wingify.e2e

import SdkDataManager
import android.content.Context
import com.wingify.ServiceContainer
import com.wingify.enums.EventEnum
import com.wingify.enums.UrlEnum
import com.wingify.interfaces.networking.HttpMethods
import com.wingify.interfaces.networking.NetworkClientInterface
import com.wingify.models.user.WingifyInitOptions
import com.wingify.packages.network_layer.client.NetworkClient
import com.wingify.packages.network_layer.manager.BatchManager
import com.wingify.packages.network_layer.manager.NetworkManager
import com.wingify.packages.network_layer.models.RequestModel
import com.wingify.packages.network_layer.models.ResponseModel
import com.wingify.providers.StorageProvider
import com.wingify.services.SettingsManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Drives the reported feedback loop end to end with the real [NetworkClient]. Every destination is
 * rewritten to a closed loopback port, so a user event fails, retries exhaust, a `vwo_sdkDebug`
 * event is created and POSTed, and that POST fails too.
 *
 * Before the fix the failed debug POST fell back into the offline queue, where the next upload cycle
 * retried it, failed again, and produced another debug event — so the queue could only grow. The
 * tests assert the queue is still empty once the cycle has run.
 *
 * This test spends the real retry backoff, which is why it lives alone in its own class.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class NetworkFailureDebugLoopTest {

    private val accountId = 906_003
    private val sdkKey = "network-failure-loop-sdk"

    private lateinit var sdkDataManager: SdkDataManager
    private lateinit var serviceContainer: ServiceContainer
    private val completedPosts = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.getApplication()
        sdkDataManager = SdkDataManager(context)
        sdkDataManager.deleteSdkData(sdkKey)
        StorageProvider.sdkDataManager = sdkDataManager
        StorageProvider.contextRef = java.lang.ref.WeakReference(context)
        BatchManager.sdkDataManager = sdkDataManager

        val options = WingifyInitOptions().apply {
            this.accountId = this@NetworkFailureDebugLoopTest.accountId
            this.sdkKey = this@NetworkFailureDebugLoopTest.sdkKey
        }
        serviceContainer = ServiceContainer(SettingsManager(options), options, null, null)
        NetworkManager.attachClient(OfflineClient())
    }

    @After
    fun tearDown() {
        sdkDataManager.deleteSdkData(sdkKey)
        StorageProvider.sdkDataManager = null
        BatchManager.sdkDataManager = null
        NetworkManager.client = null
    }

    @Test
    fun failedUserEventSendLeavesNoDebugEventInTheQueue() {
        val response = NetworkManager.post(userEventRequest(), serviceContainer)

        assertNotNull("the request must really fail, otherwise this proves nothing", response?.error)
        assertTrue(
            "a failure must be reported as a debug event: $completedPosts",
            awaitPostCompletion(EventEnum.VWO_DEBUGGER_EVENT.value),
        )
        assertQueueStaysEmpty()
    }

    /** The timer and the background worker both drive [BatchManager]; neither may grow the queue. */
    @Test
    fun uploadCycleDoesNotGrowTheQueue() {
        NetworkManager.post(userEventRequest(), serviceContainer)
        assertTrue(awaitPostCompletion(EventEnum.VWO_DEBUGGER_EVENT.value))

        runBlocking { BatchManager.start("Offline batch uploading", null) }

        assertQueueStaysEmpty()
    }

    private fun awaitPostCompletion(eventName: String): Boolean {
        val deadline = System.currentTimeMillis() + DEBUG_SEND_TIMEOUT_MILLIS
        while (System.currentTimeMillis() < deadline) {
            if (completedPosts.contains(eventName)) return true
            Thread.sleep(POLL_INTERVAL_MILLIS)
        }
        return false
    }

    /**
     * The queue write follows the failed POST in the same coroutine, so a short watch after that
     * POST completes is enough to see it. Watching rather than reading once keeps the assertion
     * from passing merely because it ran a moment too early.
     */
    private fun assertQueueStaysEmpty() {
        val watchUntil = System.currentTimeMillis() + QUEUE_SETTLE_MILLIS
        while (System.currentTimeMillis() < watchUntil) {
            assertEquals(
                "a failure must not queue the debug event it generates about itself",
                0,
                sdkDataManager.getEventCount(accountId.toLong(), sdkKey),
            )
            Thread.sleep(POLL_INTERVAL_MILLIS)
        }
    }

    private fun userEventRequest(): RequestModel {
        val request = RequestModel(
            url = CLOSED_HOST,
            method = HttpMethods.POST.value,
            path = UrlEnum.EVENTS.url,
            query = mutableMapOf("en" to "purchase"),
            body = mapOf("d" to mapOf("event" to mapOf("name" to "purchase"))),
            headers = mutableMapOf(),
            scheme = "http",
            port = CLOSED_PORT,
        )
        request.timeout = CLOSED_PORT_TIMEOUT_MILLIS
        request.eventName = "purchase"
        return request
    }

    /**
     * The real client with every destination rewritten to a closed loopback port. The run then never
     * reaches the network, and a debug event cannot accidentally succeed and skip the queue path.
     */
    private inner class OfflineClient : NetworkClientInterface {

        private val delegate = NetworkClient()

        override fun GET(request: RequestModel, serviceContainer: ServiceContainer?): ResponseModel {
            request.url = CLOSED_HOST
            request.scheme = "http"
            return delegate.GET(request, serviceContainer)
        }

        override fun POST(request: RequestModel, serviceContainer: ServiceContainer?): ResponseModel {
            request.url = CLOSED_HOST
            request.scheme = "http"
            val response = delegate.POST(request, serviceContainer)
            completedPosts.add(request.eventName)
            return response
        }
    }

    private companion object {
        /** Port 1 on loopback: nothing listens there, so connect is refused immediately. */
        const val CLOSED_HOST = "127.0.0.1"
        const val CLOSED_PORT = 1
        const val CLOSED_PORT_TIMEOUT_MILLIS = 500

        /** The user event and then the debug event each spend 1s + 2s + 4s of backoff. */
        const val DEBUG_SEND_TIMEOUT_MILLIS = 60_000L
        const val QUEUE_SETTLE_MILLIS = 500L
        const val POLL_INTERVAL_MILLIS = 50L
    }
}

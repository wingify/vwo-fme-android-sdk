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

package com.wingify.packages.network_layer.manager

import SdkDataManager
import android.content.Context
import com.wingify.ServiceContainer
import com.wingify.enums.EventEnum
import com.wingify.enums.UrlEnum
import com.wingify.interfaces.networking.HttpMethods
import com.wingify.models.user.WingifyInitOptions
import com.wingify.packages.network_layer.models.RequestModel
import com.wingify.providers.StorageProvider
import com.wingify.services.SettingsManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The offline queue exists so user events survive a short outage. Events the SDK generates about
 * its own failures are not user data: a queued `vwo_sdkDebug` is retried by the next upload cycle,
 * fails again, and manufactures another debug event, so the queue grows on every cycle and never
 * drains.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class NetworkManagerBatchQueueTest {

    private val accountId = 906_001
    private val sdkKey = "queue-guard-sdk"

    private lateinit var sdkDataManager: SdkDataManager
    private lateinit var serviceContainer: ServiceContainer

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.application
        sdkDataManager = SdkDataManager(context)
        sdkDataManager.deleteSdkData(sdkKey)
        StorageProvider.sdkDataManager = sdkDataManager
        BatchManager.sdkDataManager = sdkDataManager

        val options = WingifyInitOptions().apply {
            this.accountId = this@NetworkManagerBatchQueueTest.accountId
            this.sdkKey = this@NetworkManagerBatchQueueTest.sdkKey
        }
        serviceContainer = ServiceContainer(SettingsManager(options), options, null, null)
    }

    @After
    fun tearDown() {
        sdkDataManager.deleteSdkData(sdkKey)
        StorageProvider.sdkDataManager = null
        BatchManager.sdkDataManager = null
    }

    @Test
    fun `debug event is not queued`() {
        NetworkManager.addToBatch(requestNamed(EventEnum.VWO_DEBUGGER_EVENT.value), serviceContainer)

        assertEquals(0, queuedEventCount())
    }

    @Test
    fun `panic control ping is not queued`() {
        NetworkManager.addToBatch(requestNamed(EventEnum.VWO_COLLECT_CONTROL_PING.value), serviceContainer)

        assertEquals(0, queuedEventCount())
    }

    @Test
    fun `user event is queued`() {
        NetworkManager.addToBatch(requestNamed("purchase"), serviceContainer)

        assertEquals(1, queuedEventCount())
    }

    /** Impression requests are built without an event name; they must still reach the queue. */
    @Test
    fun `request without an event name is queued`() {
        NetworkManager.addToBatch(requestNamed(""), serviceContainer)

        assertEquals(1, queuedEventCount())
    }

    private fun queuedEventCount(): Int = sdkDataManager.getEventCount(accountId.toLong(), sdkKey)

    private fun requestNamed(eventName: String): RequestModel {
        val request = RequestModel(
            url = "collect.wingify.net",
            method = HttpMethods.POST.value,
            path = UrlEnum.EVENTS.url,
            query = mutableMapOf("en" to eventName),
            body = mapOf("d" to mapOf("event" to mapOf("name" to eventName))),
            headers = mutableMapOf(),
            scheme = "https",
            port = 0,
        )
        request.eventName = eventName
        return request
    }
}

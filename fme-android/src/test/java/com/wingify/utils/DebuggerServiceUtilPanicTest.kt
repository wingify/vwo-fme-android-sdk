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
package com.wingify.utils

import com.vwo.packages.logger.enums.LogLevelEnum
import com.wingify.ServiceContainer
import com.wingify.enums.EventEnum
import com.wingify.interfaces.logger.LogTransport
import com.wingify.interfaces.networking.NetworkClientInterface
import com.wingify.models.SdkMetaInfo
import com.wingify.models.Settings
import com.wingify.models.TroubleshootingConfiguration
import com.wingify.models.user.WingifyInitOptions
import com.wingify.packages.network_layer.manager.NetworkManager
import com.wingify.packages.network_layer.models.RequestModel
import com.wingify.packages.network_layer.models.ResponseModel
import com.wingify.services.LoggerService
import com.wingify.services.SettingsManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class DebuggerServiceUtilPanicTest {

    @Test
    fun `open troubleshooting during panic logs the blocked debug call once`() {
        val logs = mutableListOf<String>()
        val container = panickedContainer(userIds = emptyList(), logs = logs)

        sendDebugEventToVWO(
            eventProps = mapOf("uuid" to "user-1", "msg_t" to "SOME_ERROR"),
            serviceContainer = container,
        )

        assertEquals(
            listOf("[INFO]: API debug is blocked because SDK is in disable mode."),
            logs,
        )
    }

    @Test
    fun `error upload during panic and a matching uuid logs the block once`() {
        val logs = mutableListOf<String>()
        val container = panickedContainer(userIds = listOf("user-1"), logs = logs)

        LoggerService.errorLog(
            key = "UNMAPPED_ERROR_KEY",
            data = mapOf("err" to "failed"),
            debugData = mapOf("uuid" to "user-1"),
            shouldSendToVWO = true,
            serviceContainer = container,
        )

        assertEquals(1, logs.count { it.contains("API debug is blocked") })
    }

    @Test
    fun `nested sendDebugEventToVWO is skipped while an upload is in progress`() {
        val logs = mutableListOf<String>()
        val container = panickedContainer(userIds = emptyList(), logs = logs)
        val eventProps = mapOf("uuid" to "user-1", "msg_t" to "SOME_ERROR")

        withTroubleshootingUpload {
            sendDebugEventToVWO(eventProps = eventProps, serviceContainer = container)
        }
        assertEquals(emptyList<String>(), logs)

        sendDebugEventToVWO(eventProps = eventProps, serviceContainer = container)
        assertEquals(
            listOf("[INFO]: API debug is blocked because SDK is in disable mode."),
            logs,
        )
    }

    @Test
    fun `collect echo log stays local under account-wide troubleshooting`() {
        val logs = mutableListOf<String>()
        val posts = CopyOnWriteArrayList<RequestModel>()
        val uploaded = CountDownLatch(1)
        val previousClient = NetworkManager.client
        NetworkManager.attachClient(object : NetworkClientInterface {
            override fun GET(request: RequestModel, serviceContainer: ServiceContainer?): ResponseModel {
                return ResponseModel()
            }

            override fun POST(request: RequestModel, serviceContainer: ServiceContainer?): ResponseModel {
                posts.add(request)
                uploaded.countDown()
                return ResponseModel().apply {
                    statusCode = 200
                    data = "{}"
                }
            }
        })
        try {
            val container = accountWideTroubleshootingContainer(logs)
            container.panicManager.applyResponseControl("""{"d":{}}""")

            assertEquals(
                listOf(
                    "[DEBUG]: DaCDN returned a batch/collect echo only. No panic-mode or settings-refresh update was included; SDK control state unchanged",
                ),
                logs,
            )
            assertFalse(
                "collect echo must not POST vwo_sdkDebug",
                uploaded.await(300, TimeUnit.MILLISECONDS),
            )
            assertEquals(emptyList<RequestModel>(), debuggerPosts(posts))
        } finally {
            NetworkManager.attachClient(previousClient)
        }
    }

    private fun debuggerPosts(posts: List<RequestModel>): List<RequestModel> {
        val debuggerEvent = EventEnum.VWO_DEBUGGER_EVENT.value
        return posts.filter { request ->
            request.eventName == debuggerEvent || request.query?.get("en") == debuggerEvent
        }
    }

    private fun accountWideTroubleshootingContainer(logs: MutableList<String>): ServiceContainer {
        val settings = Settings().apply {
            lastUpdatedOn = 1
            troubleshooting = TroubleshootingConfiguration().apply {
                isEnabled = true
                userIds = emptyList()
            }
        }
        val options = WingifyInitOptions().apply {
            accountId = 123
            sdkKey = "echo-loop-sdk"
        }
        val container = ServiceContainer(SettingsManager(options), options, settings, null)
        container.setLoggerService(logger(container, logs))
        return container
    }

    private fun panickedContainer(userIds: List<String>, logs: MutableList<String>): ServiceContainer {
        val settings = Settings().apply {
            lastUpdatedOn = 1
            sdkMetaInfo = SdkMetaInfo(panic = 10)
            troubleshooting = TroubleshootingConfiguration().apply {
                isEnabled = true
                this.userIds = userIds
            }
        }
        val options = WingifyInitOptions().apply { accountId = 123 }
        val container = ServiceContainer(null, options, settings, null)
        container.panicManager.applySettingsControl(settings)
        container.setLoggerService(logger(container, logs))
        return container
    }

    private fun logger(container: ServiceContainer, logs: MutableList<String>): LoggerService {
        val transport = object : LogTransport {
            override fun log(level: LogLevelEnum, message: String?) {
                if (message != null) logs.add(message)
            }
        }
        val config = mapOf(
            "level" to "TRACE",
            "transports" to listOf(mapOf("defaultTransport" to transport)),
        )
        return LoggerService(config, container)
    }
}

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
package com.wingify.services

import android.content.ContentResolver
import android.content.Context
import com.vwo.packages.logger.enums.LogLevelEnum
import android.content.SharedPreferences
import com.wingify.ServiceContainer
import com.wingify.WingifyClient
import com.wingify.enums.EventEnum
import com.wingify.interfaces.logger.LogTransport
import com.wingify.interfaces.networking.NetworkClientInterface
import com.wingify.models.Feature
import com.wingify.models.SdkMetaInfo
import com.wingify.models.Settings
import com.wingify.models.TroubleshootingConfiguration
import com.wingify.models.user.WingifyInitOptions
import com.wingify.models.user.WingifyUserContext
import com.wingify.packages.network_layer.manager.NetworkManager
import com.wingify.packages.network_layer.models.RequestModel
import com.wingify.packages.network_layer.models.ResponseModel
import com.wingify.packages.segmentation_evaluator.evaluators.SegmentEvaluator
import com.wingify.packages.segmentation_evaluator.evaluators.SegmentOperandEvaluator
import com.wingify.packages.storage.GatewayResponseStore
import com.wingify.providers.StorageProvider
import com.wingify.utils.UUIDUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LoggerServiceUploadGateTest {

    @Test
    fun `debugLog uploads when the uuid is listed`() {
        val logs = mutableListOf<String>()
        val container = container(logs, userIds = listOf("user-1"))

        LoggerService.debugLog(
            key = "API_CALLED",
            data = mapOf("apiName" to "gate"),
            debugData = mapOf("uuid" to "user-1"),
            serviceContainer = container,
        )

        assertEquals(
            listOf(
                "[DEBUG]: API called: gate",
                "[INFO]: API debug is blocked because SDK is in disable mode.",
            ),
            logs,
        )
    }

    @Test
    fun `infoLog uploads when uuid is missing and userIds is listed`() {
        val logs = mutableListOf<String>()
        val container = container(logs, userIds = listOf("user-1"))

        LoggerService.infoLog(
            key = "SETTINGS_FETCH_SUCCESS",
            serviceContainer = container,
        )

        assertEquals(
            listOf(
                "[INFO]: Settings fetched successfully",
                "[INFO]: API debug is blocked because SDK is in disable mode.",
            ),
            logs,
        )
    }

    @Test
    fun `infoLog uploads when context uuid is listed`() {
        val logs = mutableListOf<String>()
        val context = WingifyUserContext().apply { id = "user-1" }
        val container = container(logs, userIds = listOf(listedUuid("user-1")))

        LoggerService.infoLog(
            key = "SETTINGS_FETCH_SUCCESS",
            context = context,
            serviceContainer = container,
        )

        assertEquals(
            listOf(
                "[INFO]: Settings fetched successfully",
                "[INFO]: API debug is blocked because SDK is in disable mode.",
            ),
            logs,
        )
    }

    @Test
    fun `infoLog does not upload when context uuid is unknown`() {
        val logs = mutableListOf<String>()
        val context = WingifyUserContext().apply { id = "other-user" }
        val container = container(logs, userIds = listOf(listedUuid("user-1")))

        LoggerService.infoLog(
            key = "SETTINGS_FETCH_SUCCESS",
            context = context,
            serviceContainer = container,
        )

        assertEquals(listOf("[INFO]: Settings fetched successfully"), logs)
    }

    @Test
    fun `infoLog does not treat a blank uuid as present`() {
        val logs = mutableListOf<String>()
        val context = WingifyUserContext().apply { id = "other-user" }
        val container = container(logs, userIds = listOf(listedUuid("user-1")))

        LoggerService.infoLog(
            key = "SETTINGS_FETCH_SUCCESS",
            debugData = mapOf("uuid" to ""),
            context = context,
            serviceContainer = container,
        )

        assertEquals(listOf("[INFO]: Settings fetched successfully"), logs)
    }

    @Test
    fun `infoLog does not upload an unknown uuid`() {
        val logs = mutableListOf<String>()
        val container = container(logs, userIds = listOf("user-1"))

        LoggerService.infoLog(
            key = "SETTINGS_FETCH_SUCCESS",
            debugData = mapOf("uuid" to "other"),
            serviceContainer = container,
        )

        assertEquals(listOf("[INFO]: Settings fetched successfully"), logs)
    }

    @Test
    fun `debugLog uploads when userIds is empty and uuid is missing`() {
        val logs = mutableListOf<String>()
        val container = container(logs, userIds = emptyList())

        LoggerService.debugLog(
            key = "API_CALLED",
            data = mapOf("apiName" to "gate"),
            debugData = mapOf("an" to "other"),
            serviceContainer = container,
        )

        assertEquals(
            listOf(
                "[DEBUG]: API called: gate",
                "[INFO]: API debug is blocked because SDK is in disable mode.",
            ),
            logs,
        )
    }

    @Test
    fun `infoLog does not upload when troubleshooting config is missing`() {
        val logs = mutableListOf<String>()
        val container = container(logs, userIds = null)

        LoggerService.infoLog(
            key = "SETTINGS_FETCH_SUCCESS",
            serviceContainer = container,
        )

        assertEquals(listOf("[INFO]: Settings fetched successfully"), logs)
    }

    @Test
    fun `batch processing logs stay local when troubleshooting is on`() {
        val logs = mutableListOf<String>()
        val container = container(logs, userIds = emptyList())

        LoggerService.infoLog(
            key = "BATCH_PROCESSING_FINISHED",
            data = mapOf("count" to "2", "status" to "true", "name" to "flush"),
            serviceContainer = container,
        )
        LoggerService.infoLog(
            key = "BATCH_UPLOAD_ERROR",
            data = mapOf("err" to "timeout"),
            serviceContainer = container,
        )

        assertEquals(
            listOf(
                "[INFO]: Batch: Finished uploading 2 events with status: true, triggered by flush",
                "[INFO]: Event batch could not be uploaded. Error: timeout",
            ),
            logs,
        )
    }

    @Test
    fun `debugLog with empty userIds does not enqueue another debugger post for a collect echo`() {
        val logs = mutableListOf<String>()
        val posts = CopyOnWriteArrayList<RequestModel>()
        val firstPost = CountDownLatch(1)
        val anotherPost = CountDownLatch(1)
        val previousClient = NetworkManager.client
        NetworkManager.attachClient(object : NetworkClientInterface {
            override fun GET(request: RequestModel, serviceContainer: ServiceContainer?): ResponseModel {
                return ResponseModel()
            }

            override fun POST(request: RequestModel, serviceContainer: ServiceContainer?): ResponseModel {
                posts.add(request)
                if (debuggerPosts(posts).size == 1) firstPost.countDown() else anotherPost.countDown()
                return ResponseModel().apply {
                    statusCode = 200
                    data = """{"d":{}}"""
                }
            }
        })
        try {
            val container = container(logs, userIds = emptyList(), panic = false)

            LoggerService.debugLog(
                key = "API_CALLED",
                data = mapOf("apiName" to "gate"),
                serviceContainer = container,
            )

            assertTrue(firstPost.await(2, TimeUnit.SECONDS))
            assertFalse(
                "COLLECT_RESPONSE_BATCH_ECHO_IGNORED must not enqueue another debugger POST",
                anotherPost.await(300, TimeUnit.MILLISECONDS),
            )
            assertEquals(1, debuggerPosts(posts).size)
            assertTrue(logs.any { it.contains("batch/collect echo") })
        } finally {
            NetworkManager.attachClient(previousClient)
        }
    }

    @Test
    fun `debugLog posts the user visId when userIds is empty and context has an id`() {
        val logs = mutableListOf<String>()
        val posts = CopyOnWriteArrayList<RequestModel>()
        val posted = CountDownLatch(1)
        val previousClient = NetworkManager.client
        NetworkManager.attachClient(object : NetworkClientInterface {
            override fun GET(request: RequestModel, serviceContainer: ServiceContainer?): ResponseModel {
                return ResponseModel()
            }

            override fun POST(request: RequestModel, serviceContainer: ServiceContainer?): ResponseModel {
                posts.add(request)
                if (debuggerPosts(posts).isNotEmpty()) posted.countDown()
                return ResponseModel().apply {
                    statusCode = 200
                    data = """{"d":{}}"""
                }
            }
        })
        try {
            val context = WingifyUserContext().apply { id = "user-1" }
            val container = container(logs, userIds = emptyList(), panic = false)

            LoggerService.debugLog(
                key = "API_CALLED",
                data = mapOf("apiName" to "gate"),
                debugData = mapOf("an" to "gate"),
                context = context,
                serviceContainer = container,
            )

            assertTrue(posted.await(2, TimeUnit.SECONDS))
            assertEquals(listedUuid("user-1"), visId(debuggerPosts(posts).first()))
        } finally {
            NetworkManager.attachClient(previousClient)
        }
    }

    @Test
    fun `debugLog posts the device visId and errorLog keeps it when uuid is not stamped`() {
        val deviceId = "device-1"
        val logs = mutableListOf<String>()
        val posts = CopyOnWriteArrayList<RequestModel>()
        val errorPosted = CountDownLatch(1)
        val appContext = mock(Context::class.java)
        val resolver = mock(ContentResolver::class.java)
        whenever(appContext.contentResolver).thenReturn(resolver)
        val previousClient = NetworkManager.client
        mockStatic(android.provider.Settings.Secure::class.java).use {
            whenever(
                android.provider.Settings.Secure.getString(
                    resolver,
                    android.provider.Settings.Secure.ANDROID_ID,
                )
            ).thenReturn(deviceId)
            NetworkManager.attachClient(object : NetworkClientInterface {
                override fun GET(request: RequestModel, serviceContainer: ServiceContainer?): ResponseModel {
                    return ResponseModel()
                }

                override fun POST(request: RequestModel, serviceContainer: ServiceContainer?): ResponseModel {
                    posts.add(request)
                    if (request.body.toString().contains("INVALID_PARAM")) errorPosted.countDown()
                    return ResponseModel().apply {
                        statusCode = 200
                        data = """{"d":{}}"""
                    }
                }
            })
            try {
                val context = WingifyUserContext().apply {
                    id = null
                    shouldUseDeviceIdAsUserId = true
                }
                val container = container(
                    logs,
                    userIds = listOf(listedUuid(deviceId)),
                    appContext = appContext,
                    panic = false,
                )
                val debugData = mutableMapOf<String, Any>("an" to "track")

                LoggerService.debugLog(
                    key = "API_CALLED",
                    data = mapOf("apiName" to "track"),
                    debugData = debugData,
                    context = context,
                    serviceContainer = container,
                )
                LoggerService.errorLog(
                    key = "INVALID_PARAM",
                    data = mapOf(
                        "apiName" to "track",
                        "key" to "eventName",
                        "type" to "Int",
                        "correctType" to "String",
                    ),
                    debugData = debugData,
                    shouldSendToVWO = true,
                    serviceContainer = container,
                )

                assertTrue(errorPosted.await(2, TimeUnit.SECONDS))
                val deviceUuid = listedUuid(deviceId)
                val debugPost = debuggerPosts(posts).first { it.body.toString().contains("API_CALLED") }
                assertEquals(deviceUuid, visId(debugPost))
                val errorPost = posts.first { it.body.toString().contains("INVALID_PARAM") }
                assertEquals(deviceUuid, visId(errorPost))
            } finally {
                NetworkManager.attachClient(previousClient)
            }
        }
    }

    @Test
    fun `errorLog after debugLog keeps the user uuid on a shared track-style map`() {
        val userUuid = listedUuid("user-1")
        val logs = mutableListOf<String>()
        val posts = CopyOnWriteArrayList<RequestModel>()
        val errorPosted = CountDownLatch(1)
        val previousClient = NetworkManager.client
        NetworkManager.attachClient(object : NetworkClientInterface {
            override fun GET(request: RequestModel, serviceContainer: ServiceContainer?): ResponseModel {
                return ResponseModel()
            }

            override fun POST(request: RequestModel, serviceContainer: ServiceContainer?): ResponseModel {
                posts.add(request)
                if (request.body.toString().contains("INVALID_PARAM")) errorPosted.countDown()
                return ResponseModel().apply {
                    statusCode = 200
                    data = """{"d":{}}"""
                }
            }
        })
        try {
            val context = WingifyUserContext().apply { id = "user-1" }
            val container = container(logs, userIds = listOf(userUuid), panic = false)
            val debugData = mutableMapOf<String, Any>("an" to "track")
            context.getUuid(container).let { debugData["uuid"] = it }

            LoggerService.debugLog(
                key = "API_CALLED",
                data = mapOf("apiName" to "track"),
                debugData = debugData,
                context = context,
                serviceContainer = container,
            )
            LoggerService.errorLog(
                key = "INVALID_PARAM",
                data = mapOf(
                    "apiName" to "track",
                    "key" to "eventName",
                    "type" to "Int",
                    "correctType" to "String",
                ),
                debugData = debugData,
                shouldSendToVWO = true,
                serviceContainer = container,
            )

            assertTrue(errorPosted.await(2, TimeUnit.SECONDS))
            val errorPost = posts.first { it.body.toString().contains("INVALID_PARAM") }
            assertEquals(userUuid, visId(errorPost))
        } finally {
            NetworkManager.attachClient(previousClient)
        }
    }

    @Test
    fun `cached list attribute log uploads for a listed user`() {
        val logs = mutableListOf<String>()
        val context = WingifyUserContext().apply { id = "user-1" }
        val container = container(logs, userIds = listOf(listedUuid("user-1")))
        val store = memoryGatewayStore()
        val previousStore = StorageProvider.gatewayStore
        StorageProvider.gatewayStore = store
        try {
            val feature = Feature().apply { key = "feature-1" }
            val properties = mapOf("country" to "US", "_vwoUserId" to "user-1")
            val cacheKey = store.getStorageKeyForAttributeCheck("feature-1", "list-1", "US", "user-1", true)
            store.saveBoolean(cacheKey, true)
            store.saveLong("${cacheKey}_expiry", System.currentTimeMillis() + 60_000)
            val dsl = WingifyClient.objectMapper.readTree("""{"country":"inlist(list-1)"}""")

            val matched = SegmentOperandEvaluator(container).evaluateCustomVariableDSL(
                dsl,
                properties,
                accountId = 123,
                feature = feature,
                context = context,
            )

            assertTrue(matched)
            assertEquals(
                listOf(
                    "[INFO]: Found evaluation result of list attribute in cache: true",
                    "[INFO]: API debug is blocked because SDK is in disable mode.",
                ),
                logs,
            )
        } finally {
            StorageProvider.gatewayStore = previousStore
        }
    }

    @Test
    fun `cached user list log uploads for a listed user`() {
        val logs = mutableListOf<String>()
        val context = WingifyUserContext().apply { id = "user-1" }
        val container = container(logs, userIds = listOf(listedUuid("user-1")))
        val store = memoryGatewayStore()
        val previousStore = StorageProvider.gatewayStore
        StorageProvider.gatewayStore = store
        try {
            val feature = Feature().apply { key = "feature-1" }
            val properties = mapOf<String, Any>("_vwoUserId" to "user-1")
            val cacheKey = store.getStorageKeyForAttributeCheck(
                "feature-1",
                "list-1",
                "user-1",
                "user-1",
                false,
            )
            store.saveBoolean(cacheKey, true)
            store.saveLong("${cacheKey}_expiry", System.currentTimeMillis() + 60_000)
            val evaluator = SegmentEvaluator(container).apply {
                this.context = context
                this.feature = feature
            }
            val dsl = WingifyClient.objectMapper.readTree("""{"user":"inlist(list-1)"}""")

            val matched = evaluator.isSegmentationValid(dsl, properties)

            assertTrue(matched)
            assertEquals(
                listOf(
                    "[INFO]: Found evaluation result of list attribute in cache: true",
                    "[INFO]: API debug is blocked because SDK is in disable mode.",
                ),
                logs,
            )
        } finally {
            StorageProvider.gatewayStore = previousStore
        }
    }

    @Test
    fun `infoLog uploads when the listed uuid is the device id`() {
        val deviceId = "device-1"
        val logs = mutableListOf<String>()
        val appContext = mock(Context::class.java)
        val resolver = mock(ContentResolver::class.java)
        whenever(appContext.contentResolver).thenReturn(resolver)
        mockStatic(android.provider.Settings.Secure::class.java).use {
            whenever(
                android.provider.Settings.Secure.getString(
                    resolver,
                    android.provider.Settings.Secure.ANDROID_ID,
                )
            ).thenReturn(deviceId)
            val context = WingifyUserContext().apply {
                id = null
                shouldUseDeviceIdAsUserId = true
            }
            val container = container(
                logs,
                userIds = listOf(listedUuid(deviceId)),
                appContext = appContext,
            )

            LoggerService.infoLog(
                key = "SETTINGS_FETCH_SUCCESS",
                context = context,
                serviceContainer = container,
            )
        }

        assertEquals(
            listOf(
                "[INFO]: Settings fetched successfully",
                "[INFO]: API debug is blocked because SDK is in disable mode.",
            ),
            logs,
        )
    }

    private fun visId(request: RequestModel): String? {
        val data = request.body?.get("d") as? Map<*, *> ?: return null
        return data["visId"] as? String
    }

    private fun memoryGatewayStore(): GatewayResponseStore {
        val data = HashMap<String, Any>()
        val editor = mock(SharedPreferences.Editor::class.java)
        val prefs = mock(SharedPreferences::class.java)
        val appContext = mock(Context::class.java)
        whenever(editor.putBoolean(any(), any())).thenAnswer { invocation ->
            data[invocation.getArgument(0)] = invocation.getArgument<Boolean>(1)
            editor
        }
        whenever(editor.putLong(any(), any())).thenAnswer { invocation ->
            data[invocation.getArgument(0)] = invocation.getArgument<Long>(1)
            editor
        }
        whenever(editor.apply()).then { }
        whenever(prefs.edit()).thenReturn(editor)
        whenever(prefs.contains(any())).thenAnswer { data.containsKey(it.getArgument<String>(0)) }
        whenever(prefs.getBoolean(any(), any())).thenAnswer {
            data[it.getArgument<String>(0)] as? Boolean ?: it.getArgument(1)
        }
        whenever(prefs.getLong(any(), any())).thenAnswer {
            data[it.getArgument<String>(0)] as? Long ?: it.getArgument(1)
        }
        whenever(appContext.getSharedPreferences(any(), any())).thenReturn(prefs)
        return GatewayResponseStore(appContext)
    }

    private fun debuggerPosts(posts: List<RequestModel>): List<RequestModel> {
        val debuggerEvent = EventEnum.VWO_DEBUGGER_EVENT.value
        return posts.filter { request ->
            request.eventName == debuggerEvent || request.query?.get("en") == debuggerEvent
        }
    }

    private fun container(
        logs: MutableList<String>,
        userIds: List<String>?,
        appContext: Context? = null,
        panic: Boolean = true,
    ): ServiceContainer {
        val settings = Settings().apply {
            lastUpdatedOn = 1
            if (panic) sdkMetaInfo = SdkMetaInfo(panic = 10)
            if (userIds != null) {
                troubleshooting = TroubleshootingConfiguration().apply {
                    isEnabled = true
                    this.userIds = userIds
                }
            }
        }
        val options = WingifyInitOptions().apply {
            accountId = 123
            context = appContext
        }
        val serviceContainer = ServiceContainer(SettingsManager(options), options, settings, null)
        if (panic) serviceContainer.panicManager.applySettingsControl(settings)
        serviceContainer.setLoggerService(logger(serviceContainer, logs))
        return serviceContainer
    }

    private fun listedUuid(userId: String): String = UUIDUtils.getUUID(userId, "123")

    private fun logger(serviceContainer: ServiceContainer, logs: MutableList<String>): LoggerService {
        val transport = object : LogTransport {
            override fun log(level: LogLevelEnum, message: String?) {
                if (message != null) logs.add(message)
            }
        }
        val config = mapOf(
            "level" to "TRACE",
            "transports" to listOf(mapOf("defaultTransport" to transport)),
        )
        return LoggerService(config, serviceContainer)
    }
}

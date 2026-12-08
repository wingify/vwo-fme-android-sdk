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
package com.vwo.services

import com.wingify.ServiceContainer
import com.wingify.models.user.WingifyInitOptions
import com.wingify.models.user.WingifyUserContext
import com.wingify.packages.storage.Connector
import com.wingify.packages.storage.LocalStorageController
import com.wingify.packages.storage.Storage
import com.wingify.providers.StorageProvider
import com.wingify.services.StorageService
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Locking and alias-cleanup behaviour of [StorageService.removeDataInStorage].
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class StorageServiceTest {

    @Before
    fun setUp() {
        StorageProvider.contextRef = WeakReference(RuntimeEnvironment.application)
        identityStore().clearData(IDENTITY_STORE_KEY)
    }

    @After
    fun tearDown() {
        identityStore().clearData(IDENTITY_STORE_KEY)
        StorageProvider.contextRef = WeakReference(null)
    }

    @Test
    fun fullWipeWaitsForInFlightSetThenDeletes() {
        val connector = BlockingConnector()
        val service = storageService(connector)
        val context = user(USER)

        val setThread = thread {
            service.setDataInStorage(
                mapOf("featureKey" to FEATURE, "userId" to USER, "rolloutKey" to "r")
            )
        }
        assertTrue(connector.inSet.await(5, TimeUnit.SECONDS))

        val removeDone = CountDownLatch(1)
        val removeThread = thread {
            service.removeDataInStorage(null, context)
            removeDone.countDown()
        }

        assertFalse(removeDone.await(200, TimeUnit.MILLISECONDS))
        connector.releaseSet.countDown()
        assertTrue(removeDone.await(5, TimeUnit.SECONDS))
        setThread.join(5_000)
        removeThread.join(5_000)
        assertNull(connector.get(FEATURE, USER))
    }

    @Test
    fun fullWipeDropsAliasMappingWhenAliasingEnabled() {
        seedIdentity(USER_AND_OTHER)
        storageService(aliasing = true).removeDataInStorage(null, user(USER))

        val remaining = identityStore().getString(IDENTITY_STORE_KEY)
        assertFalse(remaining.contains(USER))
        assertFalse(remaining.contains("canonical-1"))
        assertTrue(remaining.contains("other"))
    }

    @Test
    fun fullWipeDropsAliasMappingForCanonicalUserId() {
        seedIdentity(USER_AND_OTHER)
        storageService(aliasing = true).removeDataInStorage(null, user("canonical-1"))

        val remaining = identityStore().getString(IDENTITY_STORE_KEY)
        assertFalse(remaining.contains("canonical-1"))
        assertTrue(remaining.contains("other"))
    }

    @Test
    fun fullWipeKeepsAliasMappingWhenAliasingDisabled() {
        seedIdentity(USER_AND_OTHER)
        storageService(aliasing = false).removeDataInStorage(null, user(USER))

        val remaining = identityStore().getString(IDENTITY_STORE_KEY)
        assertTrue(remaining.contains(USER))
        assertTrue(remaining.contains("other"))
    }

    private fun storageService(
        connector: Connector = MemoryConnector(),
        aliasing: Boolean = false,
    ): StorageService {
        val options = WingifyInitOptions().apply {
            sdkKey = "k"
            accountId = 1
            isAliasingEnabled = aliasing
        }
        val container = ServiceContainer(null, options, null, null)
        container.storage = Storage().apply { attachConnector(connector) }
        return StorageService(container)
    }

    private fun user(id: String) = WingifyUserContext().apply { this.id = id }

    private fun identityStore() = LocalStorageController(RuntimeEnvironment.application)

    private fun seedIdentity(json: String) {
        identityStore().saveString(IDENTITY_STORE_KEY, json)
    }

    private class MemoryConnector : Connector() {
        override fun set(data: Map<String, Any>) {}
        override fun get(featureKey: String?, userId: String?): Any? = null
        override fun remove(featureKey: String?, userId: String?) {}
    }

    private class BlockingConnector : Connector() {
        val inSet = CountDownLatch(1)
        val releaseSet = CountDownLatch(1)
        private val stored = ConcurrentHashMap<String, Map<String, Any>>()

        override fun set(data: Map<String, Any>) {
            inSet.countDown()
            check(releaseSet.await(5, TimeUnit.SECONDS))
            stored["${data["featureKey"]}_${data["userId"]}"] = data
        }

        override fun get(featureKey: String?, userId: String?): Any? =
            stored["${featureKey}_${userId}"]

        override fun remove(featureKey: String?, userId: String?) {
            if (userId == null) return
            if (featureKey != null) {
                stored.remove("${featureKey}_${userId}")
                return
            }
            stored.entries.removeAll { it.value["userId"] == userId }
        }
    }

    private companion object {
        const val FEATURE = "feature1"
        const val USER = "user-1"
        const val IDENTITY_STORE_KEY = "vwo_identity_store_final"
        const val USER_AND_OTHER =
            """[{"aliasId":"user-1","userId":"canonical-1"},{"aliasId":"other","userId":"canonical-2"}]"""
    }
}

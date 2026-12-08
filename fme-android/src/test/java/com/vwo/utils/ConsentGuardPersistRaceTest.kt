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
package com.vwo.utils

import com.vwo.testcases.StorageTest
import com.wingify.ServiceContainer
import com.wingify.decorators.StorageDecorator
import com.wingify.models.user.WingifyInitOptions
import com.wingify.models.user.WingifyUserContext
import com.wingify.packages.storage.Storage
import com.wingify.providers.ServiceContainerProvider
import com.wingify.services.StorageService
import com.wingify.utils.ConsentGuard
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.junit.MockitoJUnitRunner

/**
 * Regression tests for consent withdraw racing an in-flight evaluation that persists
 * after [ConsentGuard.withdraw] (wipe-once must not allow a late write to restick).
 */
@RunWith(MockitoJUnitRunner::class)
class ConsentGuardPersistRaceTest {

    private lateinit var storage: StorageTest

    @Before
    fun setup() {
        ConsentGuard.clearWipedUserIds()
        ServiceContainerProvider.clearAllServiceContainers()
        storage = StorageTest()
        storeContainer(storage)
    }

    @After
    fun tearDown() {
        ConsentGuard.clearWipedUserIds()
        ServiceContainerProvider.clearAllServiceContainers()
    }

    /**
     * Simulates [com.wingify.api.GetFlagAPI] passing [ConsentGuard.denyUserWork] while
     * consented, then [ConsentGuard.setHasConsented] `(false)` before persist.
     */
    @Test
    fun latePersistAfterWithdrawDoesNotRestickStoredDecision() {
        seed()
        val context = user(consented = true)
        val container = serviceContainer()
        val storageService = StorageService(container)

        ConsentGuard.setHasConsented(context, false, null)
        assertFalse(context.hasConsented)
        assertNull(storage.get(FEATURE, USER))

        StorageDecorator().setDataInStorage(
            mapOf(
                "featureKey" to FEATURE,
                "userId" to USER,
                "rolloutKey" to "feature1_rolloutRule1",
                "rolloutVariationId" to 1,
                "context" to context,
            ),
            storageService,
        )

        assertNull(
            "Persist after withdraw must not restick; wipe-once would skip a later wipe",
            storage.get(FEATURE, USER),
        )
        val removesAfterWithdraw = storage.removeCount
        ConsentGuard.denyUserWork(context, "getFlag", container)
        assertEquals(removesAfterWithdraw, storage.removeCount)
    }

    /**
     * Same race on empty storage: withdraw completes before the late write.
     */
    @Test
    fun latePersistAfterWithdrawOnEmptyStorageDoesNotRestick() {
        val context = user(consented = true)
        val storageService = StorageService(serviceContainer())

        ConsentGuard.setHasConsented(context, false, null)
        assertTrue(storage.removeCount >= 1)

        StorageDecorator().setDataInStorage(
            mapOf(
                "featureKey" to FEATURE,
                "userId" to USER,
                "rolloutKey" to "feature1_rolloutRule1",
                "rolloutVariationId" to 1,
                "context" to context,
            ),
            storageService,
        )

        assertNull(storage.get(FEATURE, USER))
    }

    private fun user(consented: Boolean) =
        WingifyUserContext().apply {
            id = USER
            hasConsented = consented
        }

    private fun seed() {
        storage.set(
            mapOf(
                "featureKey" to FEATURE,
                "userId" to USER,
                "rolloutKey" to "feature1_rolloutRule1",
                "rolloutVariationId" to 1,
            ),
        )
    }

    private fun serviceContainer(): ServiceContainer {
        val options = WingifyInitOptions().apply {
            accountId = ACCOUNT
            sdkKey = SDK_KEY
            storage = storage
        }
        val container = ServiceContainer(null, options, null, null)
        container.storage = Storage().apply { attachConnector(storage) }
        return container
    }

    private fun storeContainer(connector: StorageTest) {
        val options = WingifyInitOptions().apply {
            accountId = ACCOUNT
            sdkKey = SDK_KEY
            storage = connector
        }
        val container = ServiceContainer(null, options, null, null)
        container.storage = Storage().apply { attachConnector(connector) }
        ServiceContainerProvider.storeServiceContainer(ACCOUNT, SDK_KEY, container)
    }

    private companion object {
        const val FEATURE = "feature1"
        const val USER = "user-1"
        const val ACCOUNT = 1
        const val SDK_KEY = "k"
    }
}

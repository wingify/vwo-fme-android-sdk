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

import android.content.ContentResolver
import android.content.Context
import android.provider.Settings
import com.vwo.testcases.StorageTest
import com.wingify.ServiceContainer
import com.wingify.Wingify
import com.wingify.models.user.WingifyInitOptions
import com.wingify.models.user.WingifyUserContext
import com.wingify.packages.storage.Storage
import com.wingify.providers.ServiceContainerProvider
import com.wingify.utils.ConsentGuard
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mock
import org.mockito.Mockito.mockStatic
import org.mockito.junit.MockitoJUnitRunner
import org.mockito.kotlin.whenever

/**
 * Wipe-once behaviour of [ConsentGuard]: first deny / [ConsentGuard.setHasConsented] `(false)`
 * deletes stored decisions for that user id; later denied calls skip the storage scan.
 */
@RunWith(MockitoJUnitRunner::class)
class ConsentGuardWipeTest {

    @Mock
    private lateinit var mockContext: Context

    @Mock
    private lateinit var mockContentResolver: ContentResolver

    private lateinit var storage: StorageTest

    @Before
    fun setup() {
        ConsentGuard.clearWipedUserIds()
        ServiceContainerProvider.clearAllServiceContainers()
        storage = StorageTest()
        storeContainer(ACCOUNT, storage)
    }

    @After
    fun tearDown() {
        ConsentGuard.clearWipedUserIds()
        ServiceContainerProvider.clearAllServiceContainers()
    }

    @Test
    fun denyUserWorkIsFalseForNullContext() {
        assertFalse(ConsentGuard.denyUserWork(null, "getFlag", null))
        assertEquals(0, storage.removeCount)
    }

    @Test
    fun denyUserWorkDoesNotWipeWhenConsented() {
        seed()
        assertFalse(ConsentGuard.denyUserWork(user(consented = true), "getFlag", null))
        assertEquals(0, storage.removeCount)
        assertNotNull(storage.get(FEATURE, USER))
    }

    @Test
    fun denyUserWorkDoesNotWipeWhenUnidentified() {
        seed("user1")
        assertTrue(ConsentGuard.denyUserWork(user(id = null, consented = false), "getFlag", null))
        assertEquals(0, storage.removeCount)
        assertNotNull(storage.get(FEATURE, "user1"))
    }

    @Test
    fun denyUserWorkDoesNotWipeWhenIdIsEmpty() {
        seed("user1")
        assertTrue(ConsentGuard.denyUserWork(user(id = "", consented = false), "getFlag", null))
        assertEquals(0, storage.removeCount)
        assertNotNull(storage.get(FEATURE, "user1"))
    }

    @Test
    fun unidentifiedDenyThenIdSetWipesOnceOnNextDeny() {
        val unidentified = user(id = null, consented = false)
        assertTrue(ConsentGuard.denyUserWork(unidentified, "getFlag", null))
        assertEquals(0, storage.removeCount)

        unidentified.id = USER
        seed()
        assertTrue(ConsentGuard.denyUserWork(unidentified, "getFlag", null))
        assertWiped(USER)
        assertTrue(ConsentGuard.denyUserWork(unidentified, "getFlag", null))
        assertEquals(1, storage.removeCount)
    }

    @Test
    fun denyUserWorkWipesOnceAcrossGatedApis() {
        val denied = user(consented = false)
        seed()
        assertTrue(ConsentGuard.denyUserWork(denied, "getFlag", null))
        val wipes = storage.removeCount
        assertWiped(USER)
        seed()
        listOf("getFlags", "trackEvent", "setAttribute", "setAlias").forEach { api ->
            assertTrue(ConsentGuard.denyUserWork(denied, api, null))
        }
        assertEquals(wipes, storage.removeCount)
    }

    @Test
    fun setHasConsentedFalseWithoutIdSetsFlagDefersWipeUntilIdentified() {
        val context = user(id = null)
        seed(USER)
        ConsentGuard.setHasConsented(context, false, null)
        assertFalse(context.hasConsented)
        assertEquals(0, storage.removeCount)
        assertNotNull(storage.get(FEATURE, USER))
        assertTrue(ConsentGuard.denyUserWork(context, "getFlag", null))
        assertEquals(0, storage.removeCount)

        context.id = USER
        assertTrue(ConsentGuard.denyUserWork(context, "getFlag", null))
        assertWiped(USER)
        assertEquals(1, storage.removeCount)
    }

    @Test
    fun setHasConsentedFalseWipesOnce() {
        val context = user()
        seed()
        ConsentGuard.setHasConsented(context, false, null)
        val wipes = storage.removeCount
        assertWiped(USER)
        seed()
        ConsentGuard.setHasConsented(context, false, null)
        assertEquals(wipes, storage.removeCount)
    }

    @Test
    fun setHasConsentedFalseThenDenyUserWorkDoesNotWipeAgain() {
        val context = user()
        seed()
        ConsentGuard.setHasConsented(context, false, null)
        val wipes = storage.removeCount
        seed()
        ConsentGuard.denyUserWork(context, "getFlag", null)
        assertEquals(wipes, storage.removeCount)
    }

    @Test
    fun denyUserWorkThenSetConsentFalseDoesNotWipeAgain() {
        val denied = user(consented = false)
        seed()
        ConsentGuard.denyUserWork(denied, "getFlag", null)
        val wipes = storage.removeCount
        seed()
        ConsentGuard.setHasConsented(denied, false, null)
        assertEquals(wipes, storage.removeCount)
    }

    @Test
    fun wipingOneUserDoesNotSkipAnother() {
        seed(USER)
        seed("user-2")
        ConsentGuard.denyUserWork(user(id = USER, consented = false), "getFlag", null)
        assertWiped(USER)
        assertNotNull(storage.get(FEATURE, "user-2"))
        ConsentGuard.denyUserWork(user(id = "user-2", consented = false), "getFlag", null)
        assertWiped("user-2")
        assertEquals(2, storage.removeCount)
    }

    @Test
    fun setHasConsentedTrueAllowsWipeAgain() {
        val context = user(consented = false)
        seed()
        ConsentGuard.denyUserWork(context, "getFlag", null)
        val wipes = storage.removeCount
        ConsentGuard.setHasConsented(context, true, null)
        seed()
        ConsentGuard.setHasConsented(context, false, null)
        assertTrue(storage.removeCount > wipes)
        assertWiped(USER)
    }

    @Test
    fun consentedApiCallAllowsWipeAgain() {
        val context = user(consented = false)
        seed()
        ConsentGuard.denyUserWork(context, "getFlag", null)
        val wipes = storage.removeCount
        context.hasConsented = true
        assertFalse(ConsentGuard.denyUserWork(context, "getFlag", null))
        seed()
        context.hasConsented = false
        assertTrue(ConsentGuard.denyUserWork(context, "getFlag", null))
        assertTrue(storage.removeCount > wipes)
        assertWiped(USER)
    }

    @Test
    fun withdrawHitsEveryContainerOnce() {
        val other = StorageTest()
        storeContainer(ACCOUNT + 1, other)
        seed(USER)
        seed(USER, other)
        val denied = user(consented = false)
        ConsentGuard.denyUserWork(denied, "getFlag", null)
        assertEquals(1, storage.removeCount)
        assertEquals(1, other.removeCount)
        ConsentGuard.denyUserWork(denied, "getFlag", null)
        assertEquals(1, storage.removeCount)
        assertEquals(1, other.removeCount)
    }

    @Test
    fun deviceIdUserWipesOnceThenSkips() {
        withDeviceId {
            seed(DEVICE_ID)
            val denied = deviceUser(consented = false)
            assertTrue(ConsentGuard.denyUserWork(denied, "getFlag", null))
            val wipes = storage.removeCount
            assertWiped(DEVICE_ID)
            seed(DEVICE_ID)
            assertTrue(ConsentGuard.denyUserWork(denied, "getFlag", null))
            assertEquals(wipes, storage.removeCount)
        }
    }

    @Test
    fun deviceIdUserWipesAgainAfterConsentGranted() {
        withDeviceId {
            seed(DEVICE_ID)
            val context = deviceUser()
            ConsentGuard.setHasConsented(context, false, null)
            val wipes = storage.removeCount
            assertWiped(DEVICE_ID)
            ConsentGuard.setHasConsented(context, true, null)
            seed(DEVICE_ID)
            ConsentGuard.setHasConsented(context, false, null)
            assertTrue(storage.removeCount > wipes)
            assertWiped(DEVICE_ID)
        }
    }

    @Test
    fun deviceFlagWipeDoesNotSkipExplicitId() {
        ConsentGuard.denyUserWork(deviceUser(consented = false), "getFlag", null)
        seed()
        ConsentGuard.denyUserWork(user(consented = false), "getFlag", null)
        assertWiped(USER)
    }

    @Test
    fun failedWipeIsRetriedOnNextDeny() {
        val failing = StorageTest().apply { failRemovesLeft = 1 }
        ServiceContainerProvider.clearAllServiceContainers()
        storeContainer(ACCOUNT, failing)
        seed(USER, failing)
        val denied = user(consented = false)
        ConsentGuard.denyUserWork(denied, "getFlag", null)
        assertNotNull(failing.get(FEATURE, USER))
        ConsentGuard.denyUserWork(denied, "getFlag", null)
        assertNull(failing.get(FEATURE, USER))
        assertEquals(1, failing.removeCount)
    }

    @Test
    fun clearAllInstancesAllowsWipeAgainAfterReInit() {
        seed()
        ConsentGuard.denyUserWork(user(consented = false), "getFlag", null)
        val wipes = storage.removeCount
        seed()
        Wingify.clearAllInstances()
        ConsentGuard.denyUserWork(user(consented = false), "getFlag", null)
        assertTrue(storage.removeCount > wipes)
        assertWiped(USER)
    }

    @Test
    fun clearInstanceAllowsWipeAgainAfterReInit() {
        seed()
        ConsentGuard.denyUserWork(user(consented = false), "getFlag", null)
        val wipes = storage.removeCount
        seed()
        Wingify.clearInstance(ACCOUNT, SDK_KEY)
        ConsentGuard.denyUserWork(user(consented = false), "getFlag", null)
        assertTrue(storage.removeCount > wipes)
        assertWiped(USER)
    }

    @Test
    fun failedWipeOnOneContainerRetriesEveryContainer() {
        val failing = StorageTest().apply { failRemovesLeft = 1 }
        storeContainer(ACCOUNT + 1, failing)
        seed()
        seed(USER, failing)
        val denied = user(consented = false)
        ConsentGuard.denyUserWork(denied, "getFlag", null)
        assertNull(storage.get(FEATURE, USER))
        assertNotNull(failing.get(FEATURE, USER))
        seed()
        ConsentGuard.denyUserWork(denied, "getFlag", null)
        assertWiped(USER)
        assertNull(failing.get(FEATURE, USER))
        assertEquals(2, storage.removeCount)
        assertEquals(1, failing.removeCount)
    }

    /**
     * Asserts that [storage] deleted the decision for [userId] at least once.
     *
     * @param userId Storage user id expected to be missing after a wipe.
     */
    private fun assertWiped(userId: String) {
        assertTrue(storage.removeCount >= 1)
        assertNull(storage.get(FEATURE, userId))
    }

    /**
     * Builds a context with [id] and [consented].
     *
     * @param id User id, or null / empty for unidentified cases.
     * @param consented Value of [WingifyUserContext.hasConsented].
     */
    private fun user(id: String? = USER, consented: Boolean = true) =
        WingifyUserContext().apply {
            this.id = id
            hasConsented = consented
        }

    /**
     * Builds a context that keys storage by device id rather than [WingifyUserContext.id].
     *
     * @param consented Value of [WingifyUserContext.hasConsented].
     */
    private fun deviceUser(consented: Boolean = true) =
        WingifyUserContext().apply {
            shouldUseDeviceIdAsUserId = true
            hasConsented = consented
        }

    /**
     * Writes a stored decision for [userId] into [dest].
     *
     * @param userId Payload user id to persist.
     * @param dest Connector that receives the decision. Defaults to [storage].
     */
    private fun seed(userId: String = USER, dest: StorageTest = storage) {
        dest.set(
            mapOf(
                "featureKey" to FEATURE,
                "userId" to userId,
                "rolloutKey" to "r",
                "rolloutVariationId" to 1,
            )
        )
    }

    /**
     * Registers a [ServiceContainer] so [ConsentGuard.withdraw] can reach [connector].
     *
     * @param accountId Account key used by [ServiceContainerProvider].
     * @param connector Storage attached to the container.
     * @param androidContext Optional Android context for device-id resolution.
     */
    private fun storeContainer(
        accountId: Int,
        connector: StorageTest,
        androidContext: Context? = null,
    ) {
        val options = WingifyInitOptions().apply {
            this.accountId = accountId
            sdkKey = SDK_KEY
            storage = connector
            context = androidContext
        }
        val container = ServiceContainer(null, options, null, null)
        container.storage = Storage().apply { attachConnector(connector) }
        ServiceContainerProvider.storeServiceContainer(accountId, SDK_KEY, container)
    }

    /**
     * Runs [block] with [mockContext] resolving to [DEVICE_ID], rebinding [storage]
     * to a container that can look up that Android id.
     *
     * @param block Test body that wipes or grants a device-id user.
     */
    private fun withDeviceId(block: () -> Unit) {
        whenever(mockContext.contentResolver).thenReturn(mockContentResolver)
        mockStatic(Settings.Secure::class.java).use {
            whenever(Settings.Secure.getString(mockContentResolver, Settings.Secure.ANDROID_ID))
                .thenReturn(DEVICE_ID)
            ServiceContainerProvider.clearAllServiceContainers()
            storeContainer(ACCOUNT, storage, mockContext)
            block()
        }
    }

    private companion object {
        const val FEATURE = "feature1"
        const val USER = "user-1"
        const val DEVICE_ID = "test_android_id_123"
        const val ACCOUNT = 1
        const val SDK_KEY = "k"
    }
}

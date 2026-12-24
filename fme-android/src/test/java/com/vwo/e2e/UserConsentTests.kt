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

import android.content.ContentResolver
import android.content.Context
import android.provider.Settings
import com.vwo.VWO
import com.vwo.interfaces.IVwoInitCallback
import com.vwo.models.user.VWOInitOptions
import com.vwo.models.user.VWOUserContext
import com.vwo.packages.logger.enums.LogLevelEnum
import com.vwo.testcases.StorageTest
import com.vwo.utils.DummySettingsReader
import com.wingify.WingifyBuilder
import com.wingify.interfaces.logger.LogTransport
import com.wingify.models.user.WingifyUserContext
import com.wingify.packages.storage.Connector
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
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * E2E tests for per-user consent ([WingifyUserContext.hasConsented]).
 *
 * When consent is denied the SDK is no-op for that user: flags disabled, default
 * variables, no user events. [com.wingify.WingifyClient.setHasConsented] with
 * `hasConsented = false` deletes stored decisions; a plain field assignment wipes
 * on the first later gated API call. Later denied calls only log and return.
 */
@RunWith(MockitoJUnitRunner::class)
class UserConsentTests {

    private val sdkKey = "sdk-key"
    private val accountId = 123456
    private val featureKey = "feature1"
    private val logs = CopyOnWriteArrayList<String>()
    private lateinit var vwo: VWO

    @Mock
    private lateinit var mockContext: Context

    @Mock
    private lateinit var mockContentResolver: ContentResolver

    @Before
    fun setup() {
        logs.clear()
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
    fun hasConsentedDefaultsToTrue() {
        assertTrue(WingifyUserContext().hasConsented)
        assertTrue(VWOUserContext().hasConsented)
    }

    @Test
    fun denyUserWorkIsNoOpWhenConsented() {
        val context = WingifyUserContext().apply { id = "user-1" }
        assertFalse(ConsentGuard.denyUserWork(context, "getFlag", null))
    }

    @Test
    fun denyUserWorkStopsWhenConsentDenied() {
        val context = WingifyUserContext().apply {
            id = "user-1"
            hasConsented = false
        }
        assertTrue(ConsentGuard.isDenied(context))
        assertTrue(ConsentGuard.denyUserWork(context, "getFlag", null))
    }

    @Test
    fun getFlagReturnsDisabledWhenConsentDenied() {
        initVwo()
        val context = VWOUserContext().apply {
            id = "user-1"
            hasConsented = false
        }

        val flag = vwo.getFlag(featureKey, context)

        assertFalse(flag.isEnabled())
        assertTrue(flag.getVariables().isEmpty())
        assertEquals("fallback", flag.getVariable("string", "fallback"))
    }

    @Test
    fun hasConsentedFalseWithoutIdDoesNotThrow() {
        val context = VWOUserContext()
        context.hasConsented = false
        assertFalse(context.hasConsented)
    }

    @Test
    fun setHasConsentedFalseWithoutIdDefersStorageWipe() {
        val storage = StorageTest()
        seedDecision(storage, userId = "user1")
        initVwo(storage)

        val context = VWOUserContext()
        vwo.setHasConsented(context, false)

        assertFalse(context.hasConsented)
        assertNotNull(storage.get(featureKey, "user1"))
        assertTrue(logs.any { it.contains("Set id") || it.contains("Consent withdrawn") })

        val blocked = vwo.getFlag(featureKey, context)
        assertFalse(blocked.isEnabled())
        assertNotNull(storage.get(featureKey, "user1"))

        context.id = "user1"
        val stillBlocked = vwo.getFlag(featureKey, context)
        assertFalse(stillBlocked.isEnabled())
        assertNull(storage.get(featureKey, "user1"))
    }

    @Test
    fun getFlagEvaluatesWhenConsentGranted() {
        initVwo()
        val context = VWOUserContext().apply { id = "user-1" }

        val flag = vwo.getFlag(featureKey, context)

        assertTrue(flag.isEnabled())
        assertEquals("test", flag.getVariable("string", "fallback"))
    }

    @Test
    fun trackEventNoOpsWhenConsentDenied() {
        initVwo()
        val context = VWOUserContext().apply {
            id = "123"
            hasConsented = false
        }

        val result = vwo.trackEvent("custom1", context, mapOf("key" to "value"))

        assertEquals(false, result["custom1"])
        assertTrue(logs.any { it.contains("Skipping trackEvent") })
        assertFalse(logs.any { it.contains("API called: trackEvent") })
    }

    @Test
    fun setAttributeNoOpsWhenConsentDenied() {
        initVwo()
        val context = VWOUserContext().apply {
            id = "123"
            hasConsented = false
        }

        vwo.setAttribute(mapOf("plan" to "premium"), context)

        assertTrue(logs.any { it.contains("Skipping setAttribute") })
        assertFalse(logs.any { it.contains("API called: setAttribute") })
    }

    @Test
    fun setAliasNoOpsWhenConsentDenied() {
        initVwo()
        val context = VWOUserContext().apply {
            id = "123"
            hasConsented = false
        }

        vwo.setAlias(context, "alias-1")

        assertTrue(logs.any { it.contains("Skipping setAlias") })
        assertFalse(logs.any { it.contains("Aliasing is not enabled") })
    }

    /**
     * [com.wingify.WingifyClient.getFlag] can pass the consent gate while consented, then
     * [com.wingify.WingifyClient.setHasConsented] `(false)` runs before evaluation finishes.
     * A late persist must not restick data after wipe-once.
     */
    @Test
    fun getFlagDoesNotRestickDecisionWhenConsentWithdrawnMidEvaluation() {
        val storage = StorageTest()
        val connector = StalledFirstStorageReadConnector(storage)
        initVwo(connector)
        val context = VWOUserContext().apply { id = "user-1" }

        val evaluationDone = CountDownLatch(1)
        val evaluationThread = thread {
            try {
                vwo.getFlag(featureKey, context)
            } finally {
                evaluationDone.countDown()
            }
        }

        assertTrue(
            "getFlag should reach storage read during evaluation",
            connector.firstReadStarted.await(5, TimeUnit.SECONDS),
        )
        vwo.setHasConsented(context, false)
        assertNull(storage.get(featureKey, "user-1"))

        connector.resumeEvaluation.countDown()
        assertTrue(evaluationDone.await(5, TimeUnit.SECONDS))
        evaluationThread.join(5_000)

        assertNull(
            "Late persist after withdraw must not restick; wipe-once would skip a later wipe",
            storage.get(featureKey, "user-1"),
        )
    }

    /**
     * First denied [com.wingify.WingifyClient.getFlag] wipes storage; later gated APIs
     * for the same user only log and do not call [Connector.remove] again.
     */
    @Test
    fun denyUserWorkWipesStorageOnlyOncePerUser() {
        val storage = StorageTest()
        seedDecision(storage)
        initVwo(storage)

        val denied = VWOUserContext().apply {
            id = "user-1"
            hasConsented = false
        }
        vwo.getFlag(featureKey, denied)
        val wipesAfterFirst = storage.removeCount
        assertTrue(wipesAfterFirst >= 1)
        assertNull(storage.get(featureKey, "user-1"))

        seedDecision(storage)
        vwo.getFlag(featureKey, denied)
        vwo.getFlags(arrayOf(featureKey), denied)
        vwo.trackEvent("custom1", denied)
        vwo.setAttribute(mapOf("plan" to "premium"), denied)
        vwo.setAlias(denied, "alias-1")

        assertEquals(wipesAfterFirst, storage.removeCount)
        assertTrue(logs.count { it.contains("Skipping getFlag") } >= 2)
        assertTrue(logs.any { it.contains("Skipping getFlags") })
        assertTrue(logs.any { it.contains("Skipping trackEvent") })
        assertTrue(logs.any { it.contains("Skipping setAttribute") })
        assertTrue(logs.any { it.contains("Skipping setAlias") })
    }

    /**
     * Granting consent via [com.wingify.WingifyClient.setHasConsented] allows a later
     * withdraw to delete decisions stored after the grant.
     */
    @Test
    fun storedDecisionIsWipedAgainAfterConsentGranted() {
        val storage = StorageTest()
        seedDecision(storage)
        initVwo(storage)

        val context = VWOUserContext().apply {
            id = "user-1"
            hasConsented = false
        }
        vwo.getFlag(featureKey, context)
        val wipesAfterDeny = storage.removeCount
        assertTrue(wipesAfterDeny >= 1)
        assertNull(storage.get(featureKey, "user-1"))

        vwo.setHasConsented(context, true)
        seedDecision(storage)
        assertNotNull(storage.get(featureKey, "user-1"))

        vwo.setHasConsented(context, false)
        assertTrue(storage.removeCount > wipesAfterDeny)
        assertNull(storage.get(featureKey, "user-1"))
    }

    @Test
    fun storedDecisionIsNotUsedAfterConsentWithdrawn() {
        val storage = StorageTest()
        seedDecision(storage)
        initVwo(storage)

        val withdrawn = VWOUserContext().apply {
            id = "user-1"
            hasConsented = false
        }
        val flag = vwo.getFlag(featureKey, withdrawn)

        assertFalse(flag.isEnabled())
        assertTrue(flag.getVariables().isEmpty())
        assertNull(storage.get(featureKey, "user-1"))
    }

    @Test
    fun setHasConsentedFalseDeletesStoredDecision() {
        val storage = StorageTest()
        seedDecision(storage)
        initVwo(storage)

        val withdrawn = VWOUserContext().apply { id = "user-1" }
        vwo.setHasConsented(withdrawn, false)

        assertFalse(withdrawn.hasConsented)
        assertNull(storage.get(featureKey, "user-1"))
    }

    @Test
    fun setHasConsentedTrueDoesNotDelete() {
        val storage = StorageTest()
        seedDecision(storage)
        initVwo(storage)

        val granted = VWOUserContext().apply { id = "user-1" }
        vwo.setHasConsented(granted, true)

        assertTrue(granted.hasConsented)
        assertNotNull(storage.get(featureKey, "user-1"))
    }

    @Test
    fun setHasConsentedFalseIsNoOpWhenConnectorDoesNotOverrideRemove() {
        val storage = MemoryConnector()
        storage.set(
            mapOf(
                "featureKey" to featureKey,
                "userId" to "user-1",
                "rolloutKey" to "feature1_rolloutRule1",
                "rolloutVariationId" to 1,
            )
        )
        initVwo(storage)

        val withdrawn = VWOUserContext().apply { id = "user-1" }
        vwo.setHasConsented(withdrawn, false)

        assertNotNull(storage.get(featureKey, "user-1"))
    }

    @Test
    fun setHasConsentedFalseDeletesDeviceIdKeyedDecision() {
        whenever(mockContext.contentResolver).thenReturn(mockContentResolver)
        val deviceId = "test_android_id_123"
        mockStatic(Settings.Secure::class.java).use {
            whenever(Settings.Secure.getString(mockContentResolver, Settings.Secure.ANDROID_ID))
                .thenReturn(deviceId)

            val storage = StorageTest()
            seedDecision(storage, deviceId)
            initVwo(storage, androidContext = mockContext)

            val withdrawn = VWOUserContext().apply { shouldUseDeviceIdAsUserId = true }
            vwo.setHasConsented(withdrawn, false)

            assertNull(storage.get(featureKey, deviceId))
        }
    }

    @Test
    fun setHasConsentedFalseDeletesAllStoredDecisionsForUser() {
        val storage = StorageTest()
        seedDecision(storage)
        seedDecision(storage, feature = "feature2")
        initVwo(storage)

        val withdrawn = VWOUserContext().apply { id = "user-1" }
        vwo.setHasConsented(withdrawn, false)

        assertNull(storage.get(featureKey, "user-1"))
        assertNull(storage.get("feature2", "user-1"))
    }

    @Test
    fun setHasConsentedFalseDoesNotDeleteSuffixUserId() {
        val storage = StorageTest()
        seedDecision(storage, userId = "1")
        seedDecision(storage, userId = "user_1")
        initVwo(storage)

        val withdrawn = VWOUserContext().apply { id = "1" }
        vwo.setHasConsented(withdrawn, false)

        assertNull(storage.get(featureKey, "1"))
        assertNotNull(storage.get(featureKey, "user_1"))
    }

    @Test
    fun setHasConsentedFalseWithNoStoredDataDoesNotLogRemoveError() {
        initVwo(StorageTest())

        val context = VWOUserContext().apply { id = "user-1" }
        vwo.setHasConsented(context, false)

        assertFalse(context.hasConsented)
        assertFalse(logs.any { it.contains("Error removing stored data") })
    }

    /**
     * Writes a stored decision for [userId] and [feature] so consent-withdrawal
     * tests can assert it is deleted.
     *
     * @param storage In-memory connector that overrides [Connector.remove].
     * @param userId User id stored with the decision.
     * @param feature Feature key stored with the decision.
     */
    private fun seedDecision(
        storage: StorageTest,
        userId: String = "user-1",
        feature: String = featureKey,
    ) {
        storage.set(
            mapOf(
                "featureKey" to feature,
                "userId" to userId,
                "rolloutKey" to "feature1_rolloutRule1",
                "rolloutVariationId" to 1,
            )
        )
    }

    /**
     * Initializes a [VWO] instance with dummy settings.
     *
     * @param storage Optional connector used as SDK storage.
     * @param androidContext Optional Android context for device-id resolution.
     */
    private fun initVwo(storage: Connector? = null, androidContext: Context? = null) {
        val options = VWOInitOptions().apply {
            sdkKey = this@UserConsentTests.sdkKey
            accountId = this@UserConsentTests.accountId
            isUsageStatsDisabled = true
            logger = capturingLogger()
            if (storage != null) this.storage = storage
            if (androidContext != null) context = androidContext
        }
        val settings = DummySettingsReader().settingsMap["BASIC_ROLLOUT_SETTINGS"]
        val builderSpy = spy(WingifyBuilder(options))
        settings?.let { whenever(builderSpy.getSettings(false)).thenReturn(it) }
        options.wingifyBuilder = builderSpy

        val latch = CountDownLatch(1)
        VWO.init(options, object : IVwoInitCallback {
            override fun vwoInitSuccess(vwo: VWO, message: String) {
                this@UserConsentTests.vwo = vwo
                latch.countDown()
            }

            override fun vwoInitFailed(message: String) {
                latch.countDown()
            }
        })
        latch.await(10, TimeUnit.SECONDS)
        assertTrue("VWO should initialize", ::vwo.isInitialized)
    }

    /**
     * Logger config that appends messages to [logs] for consent no-op assertions.
     *
     * @return VWO logger map with a DEBUG transport capturing log text.
     */
    private fun capturingLogger(): MutableMap<String, Any> {
        val transport = mutableMapOf<String, Any>(
            "defaultTransport" to object : LogTransport {
                override fun log(level: LogLevelEnum, message: String?) {
                    if (message != null) logs.add(message)
                }
            }
        )
        return mutableMapOf(
            "level" to "DEBUG",
            "transports" to listOf(transport),
        )
    }

    /**
     * In-memory connector that does not override [Connector.remove].
     *
     * Used to verify that [com.wingify.WingifyClient.setHasConsented] with
     * `hasConsented = false` leaves stored data when a custom connector keeps the
     * default empty [Connector.remove] implementation.
     */
    private class MemoryConnector : Connector() {
        private val storage = mutableMapOf<String, Map<String, Any?>>()

        override fun set(data: Map<String, Any>) {
            storage[data["featureKey"].toString() + "_" + data["userId"]] = data
        }

        override fun get(featureKey: String?, userId: String?): Any? {
            return storage[featureKey + "_" + userId]
        }
    }

    /**
     * Blocks the first [Connector.get] so consent can be withdrawn before evaluation persists.
     */
    private class StalledFirstStorageReadConnector(
        private val delegate: StorageTest,
    ) : Connector() {
        val firstReadStarted = CountDownLatch(1)
        val resumeEvaluation = CountDownLatch(1)
        private val stallFirstGet = AtomicBoolean(true)

        override fun get(featureKey: String?, userId: String?): Any? {
            if (stallFirstGet.compareAndSet(true, false)) {
                firstReadStarted.countDown()
                check(resumeEvaluation.await(5, TimeUnit.SECONDS))
            }
            return delegate.get(featureKey, userId)
        }

        override fun set(data: Map<String, Any>) = delegate.set(data)

        override fun remove(featureKey: String?, userId: String?) =
            delegate.remove(featureKey, userId)
    }
}

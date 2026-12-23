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
 */
package com.vwo.api

import android.os.Build
import com.vwo.models.user.VWOInitOptions
import com.vwo.packages.storage.Connector
import com.vwo.sdk.fme.BuildConfig
import com.vwo.testcases.StorageTest
import com.vwo.utils.DummySettingsReader
import com.wingify.ServiceContainer
import com.wingify.api.GetFlagAPI
import com.wingify.api.GetFlagsAPI
import com.wingify.api.TrackEventAPI
import com.wingify.constants.Constants.PLATFORM
import com.wingify.models.Feature
import com.wingify.models.Metric
import com.wingify.models.Settings
import com.wingify.models.user.WingifyInitOptions
import com.wingify.models.user.WingifyUserContext
import com.wingify.packages.logger.core.LogManager
import com.wingify.packages.storage.Storage
import com.wingify.providers.StorageProvider
import com.wingify.services.LoggerService
import com.wingify.services.SettingsManager
import com.wingify.utils.GsonUtil
import com.wingify.utils.SettingsUtil
import com.wingify.utils.UsageStats
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class RetiredFlagsApiTest {

    private val standardRetired = mapOf(
        "f1" to listOf("e1", "e2", "e3"),
        "f2" to listOf("e2"),
    )

    private lateinit var liveSettings: Settings
    private lateinit var context: WingifyUserContext

    @Before
    fun setup() {
        StorageProvider.userAgent =
            "VWO FME $PLATFORM ${BuildConfig.SDK_VERSION} ($PLATFORM/${Build.VERSION.RELEASE})"
        val reader = DummySettingsReader()
        liveSettings = GsonUtil.gson.fromJson(
            reader.settingsMap["BASIC_ROLLOUT_SETTINGS"],
            Settings::class.java,
        )
        SettingsUtil.processSettings(liveSettings)
        liveSettings.retiredFlagKeys = standardRetired
        context = WingifyUserContext().apply { id = "user-retired-flags" }
    }

    private fun createContainer(
        settings: Settings,
        attachLogger: Boolean,
    ): Pair<ServiceContainer, LogManager?> {
        val options = VWOInitOptions().apply {
            accountId = 123456
            sdkKey = "test-sdk-key"
            isUsageStatsDisabled = true
            storage = StorageTest()
        }
        val container = ServiceContainer(
            SettingsManager(options),
            options,
            settings,
            null,
        )
        container.storage = Storage().apply {
            attachConnector(options.storage as Connector)
        }
        container.usageStats = UsageStats()
        if (!attachLogger) return container to null

        val loggerConfig = mapOf<String, Any>(
            "level" to "ERROR",
            "transports" to emptyList<Map<String, Any>>(),
        )
        val loggerService = LoggerService(loggerConfig, container)
        val spyManager = spy(loggerService.logManager)
        loggerService.logManager = spyManager
        container.setLoggerService(loggerService)
        return container to spyManager
    }

    private fun createContainerWithLogger(settings: Settings): Pair<ServiceContainer, LogManager> {
        val (container, manager) = createContainer(settings, attachLogger = true)
        return container to checkNotNull(manager)
    }

    private fun retiredOnlySettings(
        retired: Map<String, List<String>>? = standardRetired,
        extraFeatures: List<Feature> = emptyList(),
    ): Settings {
        val base = Settings().apply {
            accountId = liveSettings.accountId
            version = liveSettings.version
            campaigns = liveSettings.campaigns
            features = extraFeatures
            retiredFlagKeys = retired
        }
        SettingsUtil.processSettings(base)
        return base
    }

    @Test
    fun `live getFlag evaluates without FEATURE_NOT_FOUND`() {
        val (container, spyManager) = createContainerWithLogger(liveSettings)
        val flag = GetFlagAPI.getFlag(
            "feature1",
            liveSettings,
            context,
            container,
            container.getHooksManager(),
        )
        assertTrue(flag.isEnabled())
        verify(spyManager, never()).errorLog(
            eq("FEATURE_NOT_FOUND"),
            anyOrNull(),
            anyOrNull(),
            any(),
        )
    }

    @Test
    fun `retired getFlag disabled and suppresses dacdn`() {
        val settings = retiredOnlySettings()
        val (container, spyManager) = createContainerWithLogger(settings)
        val flag = GetFlagAPI.getFlag(
            "f1",
            settings,
            context,
            container,
            container.getHooksManager(),
        )
        assertFalse(flag.isEnabled())
        verify(spyManager).errorLog(
            eq("FEATURE_NOT_FOUND"),
            anyOrNull(),
            anyOrNull(),
            eq(false),
        )
    }

    @Test
    fun `unknown getFlag disabled and reports dacdn`() {
        val settings = retiredOnlySettings()
        val (container, spyManager) = createContainerWithLogger(settings)
        assertFalse(
            GetFlagAPI.getFlag(
                "unknown",
                settings,
                context,
                container,
                container.getHooksManager(),
            ).isEnabled(),
        )
        verify(spyManager).errorLog(
            eq("FEATURE_NOT_FOUND"),
            anyOrNull(),
            anyOrNull(),
            eq(true),
        )
    }

    @Test
    fun `retired name with empty retired map reports dacdn`() {
        val settings = retiredOnlySettings(retired = null)
        val (container, spyManager) = createContainerWithLogger(settings)
        GetFlagAPI.getFlag("f1", settings, context, container, container.getHooksManager())
        verify(spyManager).errorLog(
            eq("FEATURE_NOT_FOUND"),
            anyOrNull(),
            anyOrNull(),
            eq(true),
        )
    }

    @Test
    fun `numeric event list value still retires flag key`() {
        val json = """
            {
              "accountId": 1,
              "version": 1,
              "campaigns": [],
              "features": [],
              "retiredFlagKeys": { "f1": 123 }
            }
        """.trimIndent()
        val settings = GsonUtil.gson.fromJson(json, Settings::class.java)
        SettingsUtil.processSettings(settings)
        val (container, spyManager) = createContainerWithLogger(settings)
        GetFlagAPI.getFlag("f1", settings, context, container, container.getHooksManager())
        verify(spyManager).errorLog(
            eq("FEATURE_NOT_FOUND"),
            anyOrNull(),
            anyOrNull(),
            eq(false),
        )
    }

    @Test
    fun `getFlags mixes live and retired dacdn suppression`() {
        val (container, spyManager) = createContainerWithLogger(liveSettings)
        val flags = GetFlagsAPI.getFlags(
            arrayOf("feature1", "f1"),
            liveSettings,
            context,
            container,
        )
        assertTrue(flags.get("feature1").isEnabled())
        assertFalse(flags.get("f1").isEnabled())
        verify(spyManager).errorLog(
            eq("FEATURE_NOT_FOUND"),
            anyOrNull(),
            anyOrNull(),
            eq(false),
        )
    }

    @Test
    fun `live track returns true without EVENT_NOT_FOUND`() {
        val liveMetric = Feature().apply {
            key = "navigationChanges"
            id = 99
            metrics = listOf(Metric().apply { identifier = "e1_live"; id = 1 })
        }
        val settings = retiredOnlySettings(extraFeatures = listOf(liveMetric))
        val (container, spyManager) = createContainerWithLogger(settings)
        val tracked = TrackEventAPI.track(
            settings,
            "e1_live",
            context,
            emptyMap(),
            container.getHooksManager(),
            container,
        )
        assertTrue(tracked)
        verify(spyManager, never()).errorLog(
            eq("EVENT_NOT_FOUND"),
            anyOrNull(),
            anyOrNull(),
            any(),
        )
    }

    @Test
    fun `retired track false and suppresses dacdn`() {
        val settings = retiredOnlySettings()
        val (container, spyManager) = createContainerWithLogger(settings)
        assertFalse(
            TrackEventAPI.track(
                settings,
                "e1",
                context,
                emptyMap(),
                container.getHooksManager(),
                container,
            ),
        )
        verify(spyManager).errorLog(
            eq("EVENT_NOT_FOUND"),
            anyOrNull(),
            anyOrNull(),
            eq(false),
        )
    }

    @Test
    fun `shared retired event suppresses dacdn once`() {
        val settings = retiredOnlySettings()
        val (container, spyManager) = createContainerWithLogger(settings)
        assertFalse(
            TrackEventAPI.track(
                settings,
                "e2",
                context,
                emptyMap(),
                container.getHooksManager(),
                container,
            ),
        )
        verify(spyManager).errorLog(
            eq("EVENT_NOT_FOUND"),
            anyOrNull(),
            anyOrNull(),
            eq(false),
        )
    }

    @Test
    fun `unknown track reports dacdn`() {
        val settings = retiredOnlySettings()
        val (container, spyManager) = createContainerWithLogger(settings)
        assertFalse(
            TrackEventAPI.track(
                settings,
                "unknown",
                context,
                emptyMap(),
                container.getHooksManager(),
                container,
            ),
        )
        verify(spyManager).errorLog(
            eq("EVENT_NOT_FOUND"),
            anyOrNull(),
            anyOrNull(),
            eq(true),
        )
    }

    @Test
    fun `empty event list for retired flag still sends dacdn for unlisted event`() {
        val settings = retiredOnlySettings(retired = mapOf("f1" to emptyList()))
        val (container, spyManager) = createContainerWithLogger(settings)
        GetFlagAPI.getFlag("f1", settings, context, container, container.getHooksManager())
        verify(spyManager).errorLog(
            eq("FEATURE_NOT_FOUND"),
            anyOrNull(),
            anyOrNull(),
            eq(false),
        )
        assertFalse(
            TrackEventAPI.track(
                settings,
                "e1",
                context,
                emptyMap(),
                container.getHooksManager(),
                container,
            ),
        )
        verify(spyManager).errorLog(
            eq("EVENT_NOT_FOUND"),
            anyOrNull(),
            anyOrNull(),
            eq(true),
        )
    }

    @Test
    fun `live metric wins over retired list with same name`() {
        val liveShared = Feature().apply {
            key = "live"
            id = 2
            metrics = listOf(Metric().apply { identifier = "e2"; id = 2 })
        }
        val settings = retiredOnlySettings(extraFeatures = listOf(liveShared))
        val (container, spyManager) = createContainerWithLogger(settings)
        assertTrue(
            TrackEventAPI.track(
                settings,
                "e2",
                context,
                emptyMap(),
                container.getHooksManager(),
                container,
            ),
        )
        verify(spyManager, never()).errorLog(
            eq("EVENT_NOT_FOUND"),
            anyOrNull(),
            anyOrNull(),
            any(),
        )
    }

    @Test
    fun `null logger does not crash getFlag or track`() {
        val settings = retiredOnlySettings()
        val (container, _) = createContainer(settings, attachLogger = false)
        assertFalse(
            GetFlagAPI.getFlag(
                "f1",
                settings,
                context,
                container,
                container.getHooksManager(),
            ).isEnabled(),
        )
        assertFalse(
            TrackEventAPI.track(
                settings,
                "e1",
                context,
                emptyMap(),
                container.getHooksManager(),
                container,
            ),
        )
    }
}
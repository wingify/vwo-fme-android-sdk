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
package com.wingify

import android.content.Context
import com.wingify.interfaces.networking.NetworkClientInterface
import com.wingify.models.user.WingifyInitOptions
import com.wingify.packages.network_layer.manager.NetworkManager
import com.wingify.packages.network_layer.models.RequestModel
import com.wingify.packages.network_layer.models.ResponseModel
import com.wingify.packages.storage.SettingsStore
import com.wingify.providers.StorageProvider
import com.wingify.services.SettingsManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.UnknownHostException

/**
 * Offline behaviour of [SettingsManager]: a previously stored snapshot must be usable when the
 * settings fetch fails, including with the default `cachedSettingsExpiryTime` of 0.
 *
 * The fallback used to be gated on `cachedSettingsExpiryTime != 0`, so the default configuration
 * discarded the stored snapshot and init ended with no settings at all.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class SettingsManagerOfflineCacheTest {

    private val accountId = 445_001
    private val sdkKey = "offline-cache-key"

    private val validSettings =
        "{\"sdkKey\":\"$sdkKey\",\"accountId\":$accountId,\"version\":1," +
            "\"features\":[],\"campaigns\":[]}"

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.application
        StorageProvider.settingsStore = SettingsStore(context)
        StorageProvider.settingsStore?.clearSettings(accountId, sdkKey)
        StorageProvider.settingsStore?.clearSettingsExpiry(accountId, sdkKey)
    }

    @After
    fun tearDown() {
        StorageProvider.settingsStore?.clearSettings(accountId, sdkKey)
        StorageProvider.settingsStore?.clearSettingsExpiry(accountId, sdkKey)
        StorageProvider.settingsStore = null
        // attachClient() only installs a default when none is set, so clear it explicitly to keep
        // this suite from leaking the failing client into other test classes.
        NetworkManager.client = null
    }

    @Test
    fun expiredCacheIsUsedWithDefaultExpirySetting() {
        // Written by an earlier online run; no expiry recorded, so it is not "fresh".
        StorageProvider.settingsStore?.saveSettings(validSettings, accountId, sdkKey)
        attachFailingClient()

        val settings = settingsManager(cachedSettingsExpiryTime = 0).getSettings(false)

        assertEquals(
            "the last good snapshot must be served when the fetch fails",
            validSettings,
            settings,
        )
    }

    @Test
    fun cachedSettingsAreUsedWhenNetworkFails() {
        StorageProvider.settingsStore?.saveSettings(validSettings, accountId, sdkKey)
        attachFailingClient()

        val settings = settingsManager(cachedSettingsExpiryTime = 60_000).getSettings(false)

        assertEquals(validSettings, settings)
    }

    @Test
    fun withoutCacheAndWithoutNetworkSettingsAreNull() {
        attachFailingClient()

        val settings = settingsManager(cachedSettingsExpiryTime = 0).getSettings(false)

        assertNull(
            "with no cache and no network there is nothing to serve, so init must fail",
            settings,
        )
    }

    private fun settingsManager(cachedSettingsExpiryTime: Int): SettingsManager {
        val options = WingifyInitOptions().apply {
            this.sdkKey = this@SettingsManagerOfflineCacheTest.sdkKey
            this.accountId = this@SettingsManagerOfflineCacheTest.accountId
            this.cachedSettingsExpiryTime = cachedSettingsExpiryTime
        }
        return SettingsManager(options)
    }

    /** Stands in for DNS failure / offline / bad key: never returns a usable response. */
    private fun attachFailingClient() {
        NetworkManager.attachClient(object : NetworkClientInterface {
            override fun GET(request: RequestModel, serviceContainer: ServiceContainer?): ResponseModel {
                return ResponseModel().apply {
                    statusCode = 0
                    error = UnknownHostException("offline")
                }
            }

            override fun POST(request: RequestModel, serviceContainer: ServiceContainer?): ResponseModel {
                return ResponseModel().apply {
                    statusCode = 0
                    error = UnknownHostException("offline")
                }
            }
        })
    }
}

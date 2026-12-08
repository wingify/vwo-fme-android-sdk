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

package com.vwo.packages.storage

import android.content.Context
import com.wingify.packages.storage.DefaultStorage
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.junit.Assert.*

/**
 * Unit tests for [DefaultStorage] SharedPreferences operations.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class DefaultStorageTest {

    private lateinit var context: Context
    private lateinit var defaultStorage: DefaultStorage

    @Before
    fun setUp() {
        context = RuntimeEnvironment.application
        defaultStorage = DefaultStorage(context)
    }

    @Test
    fun testSaveFeatureKey() {
        val featureKey = "testFeatureKey"
        val feature = "testFeature"
        defaultStorage.saveFeatureKey(featureKey, feature)
        val result = defaultStorage.getFeatureKey(featureKey)
        assertEquals(feature, result)
    }

    @Test
    fun testGetFeatureKey() {
        val featureKey = "testFeatureKey"
        val feature = "testFeature"
        defaultStorage.saveFeatureKey(featureKey, feature)
        val result = defaultStorage.getFeatureKey(featureKey)
        assertEquals(feature, result)
    }

    @Test
    fun testClearFeatureKey() {
        val featureKey = "testFeatureKey"
        val feature = "testFeature"
        defaultStorage.saveFeatureKey(featureKey, feature)
        defaultStorage.clearFeatureKey(featureKey)
        val result = defaultStorage.getFeatureKey(featureKey)
        assertEquals("", result)
    }

    /**
     * [DefaultStorage.clearKeysForUser] matches the JSON `userId` field, not a
     * key suffix, so `1` does not delete `user_1`.
     */
    @Test
    fun clearKeysForUserDeletesOnlyExactUserId() {
        val prefix = "123_sdk_"
        defaultStorage.saveFeatureKey("${prefix}checkout_1", """{"userId":"1"}""")
        defaultStorage.saveFeatureKey("${prefix}checkout_user_1", """{"userId":"user_1"}""")

        defaultStorage.clearKeysForUser(prefix, "1")

        assertEquals("", defaultStorage.getFeatureKey("${prefix}checkout_1"))
        assertEquals("""{"userId":"user_1"}""", defaultStorage.getFeatureKey("${prefix}checkout_user_1"))
    }

    /**
     * Leaves entries for other users untouched when no stored key matches [userId].
     */
    @Test
    fun clearKeysForUserWithNoMatchingKeysLeavesOthers() {
        val prefix = "123_sdk_"
        defaultStorage.saveFeatureKey("${prefix}checkout_other", """{"userId":"other"}""")

        defaultStorage.clearKeysForUser(prefix, "1")

        assertEquals("""{"userId":"other"}""", defaultStorage.getFeatureKey("${prefix}checkout_other"))
    }

    /**
     * Pre-1.81 sticky rows have no JSON `userId`; wipe matches the key suffix.
     */
    @Test
    fun clearKeysForUserDeletesLegacyPayloadWithoutUserId() {
        val prefix = "123_sdk_"
        defaultStorage.saveFeatureKey(
            "${prefix}checkout_user-1",
            """{"rolloutKey":"r1"}""",
        )

        defaultStorage.clearKeysForUser(prefix, "user-1")

        assertEquals("", defaultStorage.getFeatureKey("${prefix}checkout_user-1"))
    }

    /**
     * Legacy wipe scans all keys under the account/SDK prefix (no feature list required).
     */
    @Test
    fun clearKeysForUserDeletesAllLegacyFeaturesForSameUser() {
        val prefix = "123_sdk_"
        defaultStorage.saveFeatureKey("${prefix}feature1_user-1", """{"rolloutKey":"a"}""")
        defaultStorage.saveFeatureKey("${prefix}feature2_user-1", """{"rolloutKey":"b"}""")
        defaultStorage.saveFeatureKey("${prefix}feature1_user-2", """{"rolloutKey":"c"}""")

        defaultStorage.clearKeysForUser(prefix, "user-1")

        assertEquals("", defaultStorage.getFeatureKey("${prefix}feature1_user-1"))
        assertEquals("", defaultStorage.getFeatureKey("${prefix}feature2_user-1"))
        assertEquals("""{"rolloutKey":"c"}""", defaultStorage.getFeatureKey("${prefix}feature1_user-2"))
    }

    /**
     * When JSON carries a `userId`, suffix matching is not used (avoids wrong deletes).
     */
    @Test
    fun clearKeysForUserDoesNotUseSuffixWhenPayloadUserIdDiffers() {
        val prefix = "123_sdk_"
        defaultStorage.saveFeatureKey(
            "${prefix}checkout_user-1",
            """{"userId":"other","rolloutKey":"r1"}""",
        )

        defaultStorage.clearKeysForUser(prefix, "user-1")

        assertEquals(
            """{"userId":"other","rolloutKey":"r1"}""",
            defaultStorage.getFeatureKey("${prefix}checkout_user-1"),
        )
    }

    /**
     * Legacy suffix wipe for id `1` can match keys ending in `_1` (e.g. `user_1`); rows
     * written on 1.81+ stay safe via JSON `userId`.
     */
    @Test
    fun clearKeysForUserLegacySuffixWipeOfOneAlsoRemovesUser_1Key() {
        val prefix = "123_sdk_"
        defaultStorage.saveFeatureKey("${prefix}checkout_1", """{"rolloutKey":"a"}""")
        defaultStorage.saveFeatureKey("${prefix}checkout_user_1", """{"rolloutKey":"b"}""")

        defaultStorage.clearKeysForUser(prefix, "1")

        assertEquals("", defaultStorage.getFeatureKey("${prefix}checkout_1"))
        assertEquals("", defaultStorage.getFeatureKey("${prefix}checkout_user_1"))
    }
}
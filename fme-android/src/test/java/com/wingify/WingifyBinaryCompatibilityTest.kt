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

import com.wingify.models.user.WingifyInitOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test

/**
 * Guards the published `Wingify` constructor surface against removal.
 *
 * Subclasses compiled against a release link to one exact constructor descriptor and fail with
 * [NoSuchMethodError] at runtime if it disappears, which no compiler in this repo would catch.
 * The compatibility overload is `DeprecationLevel.HIDDEN`, so it is invisible to Kotlin source
 * and can only be checked reflectively.
 */
class WingifyBinaryCompatibilityTest {

    private val accountId = 771_002
    private val sdkKey = "compat-sdk-key"

    @Before
    fun setUp() {
        Wingify.clearAllInstances()
    }

    @Test
    fun threeArgumentConstructor_stillExists() {
        val constructor = declaredConstructor(includeAccountKey = false)

        assertNotNull(
            "subclasses compiled before 1.82.0 link to this constructor and would fail at runtime",
            constructor,
        )
    }

    @Test
    fun fourArgumentConstructor_exists() {
        assertNotNull(declaredConstructor(includeAccountKey = true))
    }

    /**
     * Reflection invokes synthetic members, but javac does not: a synthetic constructor is
     * invisible to a client recompiling a subclass. This is the check that catches a
     * [DeprecationLevel.HIDDEN] overload masquerading as source compatibility.
     */
    @Test
    fun threeArgumentConstructor_isNotSynthetic() {
        val constructor = declaredConstructor(includeAccountKey = false)

        assertFalse(
            "a synthetic constructor cannot be called by javac, so subclasses would stop compiling",
            constructor.isSynthetic,
        )
    }

    /** Existing is not enough: the compatibility path has to produce a working client. */
    @Test
    fun threeArgumentConstructor_buildsAUsableClient() {
        val options = WingifyInitOptions().apply {
            this.accountId = this@WingifyBinaryCompatibilityTest.accountId
            this.sdkKey = this@WingifyBinaryCompatibilityTest.sdkKey
        }
        val constructor = declaredConstructor(includeAccountKey = false).apply { isAccessible = true }

        val client = constructor.newInstance(null, options, WingifyBuilder(options))

        assertEquals(SDKState.SDK_NOT_INITIALIZED, client.getState())
    }

    private fun declaredConstructor(includeAccountKey: Boolean): java.lang.reflect.Constructor<Wingify> {
        val parameterTypes = if (includeAccountKey) {
            arrayOf(String::class.java, WingifyInitOptions::class.java, WingifyBuilder::class.java, String::class.java)
        } else {
            arrayOf(String::class.java, WingifyInitOptions::class.java, WingifyBuilder::class.java)
        }
        return Wingify::class.java.getDeclaredConstructor(*parameterTypes)
    }
}

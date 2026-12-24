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

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The enum name is public contract: it is what a listener and the logs print, so a rename is a
 * breaking change. These tests pin the exact names other VWO FME SDKs use.
 */
class SDKStateNameTest {

    @Test
    fun failedAndPanicNamesMatchOtherSdks() {
        assertEquals("SDK_INIT_FAILED", SDKState.SDK_INIT_FAILED.name)
        assertEquals("SDK_TURNED_OFF", SDKState.SDK_TURNED_OFF.name)
    }

    @Test
    fun everyValueUsesTheSdkPrefix() {
        val offenders = SDKState.values().filterNot { it.name.startsWith("SDK_") }
        assertEquals("every SDKState value must be prefixed SDK_: $offenders", emptyList<SDKState>(), offenders)
    }

    @Test
    fun initAndNeverStartedNamesMatchOtherSdks() {
        assertEquals("SDK_INITIALIZING", SDKState.SDK_INITIALIZING.name)
        assertEquals("SDK_INITIALIZED", SDKState.SDK_INITIALIZED.name)
        assertEquals("SDK_NOT_INITIALIZED", SDKState.SDK_NOT_INITIALIZED.name)
    }
}

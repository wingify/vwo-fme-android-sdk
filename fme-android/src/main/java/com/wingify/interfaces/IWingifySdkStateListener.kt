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
package com.wingify.interfaces

import com.wingify.SDKState

/**
 * Optional listener for [SDKState] updates during init and later panic latch changes.
 *
 * Set on [com.wingify.models.user.WingifyInitOptions.sdkStateListener].
 *
 * Runs on the thread that called [com.wingify.Wingify.init] for events emitted before the
 * initialization work is scheduled (including replayed events) and on the SDK's background
 * dispatcher for asynchronous ones. Hop to your own thread before touching UI.
 *
 * The listener is retained for the client's lifetime — do not capture an Activity or View.
 *
 * A duplicate [com.wingify.Wingify.init] for an account already initializing receives
 * [SDKState.SDK_INITIALIZING] and no further callback; poll [com.wingify.Wingify.getState] to
 * observe completion. An account that already completed setup (including
 * [SDKState.SDK_TURNED_OFF]) is replayed as that ready state.
 *
 * A listener that throws is logged and ignored; it never fails the init.
 */
fun interface IWingifySdkStateListener {
    /**
     * Called when initialization state changes for the account in init options.
     * Fires before success/failure callbacks when those apply.
     */
    fun onSdkStateChanged(state: SDKState)
}

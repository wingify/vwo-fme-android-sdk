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

/**
 * Represents the current initialization state of the VWO SDK.
 *
 * Every value is prefixed `SDK_` so the names read the same as the lifecycle status names used by
 * the other VWO FME SDKs. Tracks the SDK lifecycle so callers can distinguish never-initialized,
 * in-flight init, success, first-init failure, and panic (turned off).
 *
 * The enum name is part of the public contract: it is what a listener or log prints, so a value is
 * never renamed without a major version. Values are also never reordered — [ordinal] is not a
 * supported identity, so always compare by name.
 */
enum class SDKState(val message: String) {

    /**
     * SDK has not been initialized yet, or the account was cleared.
     * Distinct from [SDK_INIT_FAILED]: this account was never started, or was reset.
     */
    SDK_NOT_INITIALIZED("VWO is not initialized."),

    /**
     * SDK initialization is currently in progress.
     * This state prevents multiple concurrent initialization attempts.
     */
    SDK_INITIALIZING("VWO is already initializing."),

    /**
     * SDK has been successfully initialized and is ready for use.
     * All VWO functionality is available when the SDK is in this state.
     */
    SDK_INITIALIZED("VWO has already initialized."),

    /**
     * First initialization failed (missing credentials, wrong key, invalid schema,
     * or settings could not be loaded). Polling is not started. A later [com.wingify.Wingify.init]
     * for this account may retry. Settings fetch failures during polling must not use this.
     */
    SDK_INIT_FAILED("VWO initialization failed."),

    /**
     * SDK setup completed but panic mode is latched, so client APIs are blocked.
     * Replaces exposing panic as a separate boolean on the public status API.
     */
    SDK_TURNED_OFF("VWO is turned off."),
}
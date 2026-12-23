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
package com.wingify.models

internal fun Settings.isFlagRetired(featureKey: String): Boolean {
    val map = retiredFlagKeysMap() ?: return false
    return map.containsKey(featureKey)
}

internal fun Settings.isEventRetired(eventName: String): Boolean {
    val map = retiredFlagKeysMap() ?: return false
    return map.values.any { events -> events.contains(eventName) }
}

private fun Settings.retiredFlagKeysMap(): Map<String, List<String>>? {
    val map = retiredFlagKeys ?: return null
    if (map.isEmpty()) return null
    return map
}
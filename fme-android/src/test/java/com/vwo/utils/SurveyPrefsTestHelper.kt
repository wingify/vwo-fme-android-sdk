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
package com.vwo.utils

import android.content.Context
import com.wingify.constants.Constants.PREFS_NAME

/**
 * Test-only helper that seeds Insights-style survey event prefs
 * (`vwo_survey_tracking`) so survey segment evaluation can be exercised
 * without the Insights SDK writing real data.
 *
 * Prefs key formula matches production: `{userId}_{dslKey}`.
 */
object SurveyPrefsTestHelper {

    /**
     * Removes every entry from the Insights survey prefs.
     *
     * @param context Android context that owns `vwo_survey_tracking`.
     */
    fun clear(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    /**
     * Writes raw prefs entries (already prefixed with userId).
     * Example: `"nabin_vwo_surveyDisplayed" to "true"`.
     *
     * @param context Android context that owns `vwo_survey_tracking`.
     * @param entries Prefs key to stored value. Keys must already include the user id prefix.
     */
    fun seed(context: Context, entries: Map<String, String>) {
        val editor = context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
        entries.forEach { (key, value) -> editor.putString(key, value) }
        editor.commit()
    }

    /**
     * Builds prefs keys as `{userId}_{dslKey}` from DSL key → stored value pairs.
     * Example: `dslKeyValues("nabin", mapOf("vwo_surveyDisplayed" to "true"))`.
     *
     * @param context Android context that owns `vwo_survey_tracking`.
     * @param userId VWO user id prefixed onto each DSL key.
     * @param dslKeyValues DSL key to stored value, without the user id prefix.
     */
    fun seedForUser(context: Context, userId: String, dslKeyValues: Map<String, String>) {
        seed(context, dslKeyValues.mapKeys { (dslKey, _) -> "${userId}_$dslKey" })
    }
}

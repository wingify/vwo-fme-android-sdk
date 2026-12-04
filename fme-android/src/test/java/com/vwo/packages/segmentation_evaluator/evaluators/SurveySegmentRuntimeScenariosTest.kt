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
package com.vwo.packages.segmentation_evaluator.evaluators

import android.content.Context
import com.wingify.ServiceContainer
import com.wingify.WingifyClient
import com.wingify.models.Settings
import com.wingify.models.user.WingifyInitOptions
import com.wingify.models.user.WingifyUserContext
import com.wingify.packages.segmentation_evaluator.evaluators.SegmentEvaluator
import com.wingify.providers.StorageProvider
import com.vwo.utils.SurveyPrefsTestHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.ref.WeakReference

/**
 * Runtime-style scenarios for the pulseFeTesting survey segment DSL
 * (`PULSE_SURVEY_SEGMENT_SETTINGS.json`).
 *
 * Insights prefs are mocked via [SurveyPrefsTestHelper] (test-only).
 * Each variation's `segments` tree is evaluated with the same
 * [SegmentEvaluator] path used at getFlag pre-segmentation time.
 *
 * Note: FLAG_ROLLOUT getFlag uses `variations[0]` only (Rollout-rule-1).
 * Scenarios below still cover variations 2–4 by evaluating their segment
 * trees directly — same leaf matcher / adapter runtime path.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class SurveySegmentRuntimeScenariosTest {

    private lateinit var context: Context
    private lateinit var serviceContainer: ServiceContainer
    private lateinit var evaluator: SegmentEvaluator
    private lateinit var settings: Settings

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        StorageProvider.contextRef = WeakReference(context)
        serviceContainer = ServiceContainer(
            settingsManager = null,
            options = WingifyInitOptions(),
            settings = null,
            loggerService = null,
        )
        SurveyPrefsTestHelper.clear(context)

        val json = javaClass.classLoader!!
            .getResourceAsStream(SETTINGS_RESOURCE)!!
            .bufferedReader()
            .use { it.readText() }
        val parsedSettings = WingifyClient.objectMapper.readValue(json, Settings::class.java)
        settings = parsedSettings

        evaluator = newEvaluator()
    }

    @Test
    fun settingsFixture_containsAllFourVariationSegmentTrees() {
        val variations = settings.campaigns!!.first().variations!!
        assertEquals(4, variations.size)
        assertEquals("Rollout-rule-1", variations[0].name)
        assertEquals("pulseRolloutPositive", variations[1].name)
        assertEquals("anySurveyConditionsDsl", variations[2].name)
        assertEquals("anyQuestionConditionsDsl", variations[3].name)
        variations.forEach { assertFalse(it.segments.isEmpty()) }
    }

    @Test
    fun allMockedPrefsScenarios_matchExpectedSegmentationResults() {
        SCENARIOS.forEach { scenario ->
            SurveyPrefsTestHelper.clear(context)
            SurveyPrefsTestHelper.seedForUser(context, USER_ID, scenario.prefs)
            // Fresh evaluator per scenario — same as getFlag (setContextualData).
            evaluator = newEvaluator()

            val actual = evaluateVariation(
                variationId = scenario.variationId,
                customVariables = scenario.customVariables,
            )
            assertEquals(
                "Scenario `${scenario.name}` (variationId=${scenario.variationId})",
                scenario.expected,
                actual,
            )
        }
    }

    @Test
    fun scenario01_var1_allConditionsMet_passes() {
        runSingle(SCENARIOS.first { it.name == "var1_all_conditions_met" })
    }

    @Test
    fun scenario02_var1_missingCustomVariable_fails() {
        runSingle(SCENARIOS.first { it.name == "var1_missing_custom_variable" })
    }

    @Test
    fun scenario03_var1_missingAnySurveyDisplayed_fails() {
        runSingle(SCENARIOS.first { it.name == "var1_missing_any_survey_displayed" })
    }

    @Test
    fun scenario04_var1_specificSurveyCompletedViolatesNot_fails() {
        runSingle(SCENARIOS.first { it.name == "var1_specific_completed_violates_not" })
    }

    @Test
    fun scenario05_var1_submittedOption0ViolatesNot_fails() {
        runSingle(SCENARIOS.first { it.name == "var1_submitted_0_violates_not" })
    }

    @Test
    fun scenario07_var1_emptyPrefs_fails() {
        runSingle(SCENARIOS.first { it.name == "var1_empty_prefs" })
    }

    @Test
    fun scenario08_var2_allSpecificKeys_passes() {
        runSingle(SCENARIOS.first { it.name == "var2_all_specific_keys" })
    }

    @Test
    fun scenario09_var2_missingDisplayed_fails() {
        runSingle(SCENARIOS.first { it.name == "var2_missing_displayed" })
    }

    @Test
    fun scenario10_var2_submittedIsZero_fails() {
        runSingle(SCENARIOS.first { it.name == "var2_submitted_is_zero" })
    }

    @Test
    fun scenario11_var3_bothAnySurveyKeys_passes() {
        runSingle(SCENARIOS.first { it.name == "var3_both_any_survey_keys" })
    }

    @Test
    fun scenario12_var3_onlyThankyou_fails() {
        runSingle(SCENARIOS.first { it.name == "var3_only_thankyou" })
    }

    @Test
    fun scenario13_var3_onlyDisplayed_fails() {
        runSingle(SCENARIOS.first { it.name == "var3_only_displayed" })
    }

    @Test
    fun scenario14_var4_wildcardAndAnyQuestion_passes() {
        runSingle(SCENARIOS.first { it.name == "var4_wildcard_and_any_question" })
    }

    @Test
    fun scenario15_var4_wildcardMiss_fails() {
        runSingle(SCENARIOS.first { it.name == "var4_wildcard_miss" })
    }

    @Test
    fun scenario16_var4_anyQuestionKeyMissing_fails() {
        runSingle(SCENARIOS.first { it.name == "var4_any_question_key_missing" })
    }

    private fun runSingle(scenario: Scenario) {
        SurveyPrefsTestHelper.clear(context)
        SurveyPrefsTestHelper.seedForUser(context, USER_ID, scenario.prefs)
        val actual = evaluateVariation(scenario.variationId, scenario.customVariables)
        assertEquals(scenario.name, scenario.expected, actual)
    }

    private fun newEvaluator(): SegmentEvaluator {
        val parsed = settings
        return SegmentEvaluator(serviceContainer).apply {
            this.context = WingifyUserContext().apply { id = USER_ID }
            this.settings = parsed
            this.feature = parsed.features.firstOrNull()
        }
    }

    private fun evaluateVariation(
        variationId: Int,
        customVariables: Map<String, Any>,
    ): Boolean {
        val variation = settings.campaigns!!
            .first()
            .variations!!
            .firstOrNull { it.id == variationId }
        assertNotNull("variationId=$variationId missing from settings", variation)

        val dsl = WingifyClient.objectMapper.valueToTree(variation!!.segments)
        return evaluator.isSegmentationValid(dsl, customVariables)
    }

    private data class Scenario(
        val name: String,
        val variationId: Int,
        val prefs: Map<String, String>,
        val customVariables: Map<String, Any> = emptyMap(),
        val expected: Boolean,
    )

    companion object {
        private const val USER_ID = "nabin"
        private const val SETTINGS_RESOURCE = "PULSE_SURVEY_SEGMENT_SETTINGS.json"

        // Insights writes per-survey keys. 999 is not survey 252, so the NOT on
        // 252_vwo_surveyCompleted stays false unless that specific key is seeded.
        private const val ANY_SURVEY_ID = "999"

        private val VAR1_BASE_PASSING_PREFS = mapOf(
            "${ANY_SURVEY_ID}_vwo_surveyDisplayed" to "true",
            "${ANY_SURVEY_ID}_vwo_surveyCompleted" to "true",
            "252_vwo_surveyClosed" to "true",
            "252_vwo_surveyQuestionAttempted_1780" to "true",
            "252_vwo_surveyQuestionDisplayed_1790" to "true",
            "252_vwo_surveyQuestionSubmitted_1782" to "2",
        )

        private val VAR1_CUSTOM = mapOf("customVarKey" to "customVarValue")

        /**
         * 15 scenarios covering all 4 variation DSLs with mocked Insights prefs.
         * Keys are DSL keys only; [SurveyPrefsTestHelper.seedForUser] prefixes userId.
         */
        private val SCENARIOS = listOf(
            // --- Variation 1: Rollout-rule-1 ---
            Scenario(
                name = "var1_all_conditions_met",
                variationId = 1,
                prefs = VAR1_BASE_PASSING_PREFS,
                customVariables = VAR1_CUSTOM,
                expected = true,
            ),
            Scenario(
                name = "var1_missing_custom_variable",
                variationId = 1,
                prefs = VAR1_BASE_PASSING_PREFS,
                customVariables = emptyMap(),
                expected = false,
            ),
            Scenario(
                name = "var1_missing_any_survey_displayed",
                variationId = 1,
                prefs = VAR1_BASE_PASSING_PREFS - "${ANY_SURVEY_ID}_vwo_surveyDisplayed",
                customVariables = VAR1_CUSTOM,
                expected = false,
            ),
            Scenario(
                name = "var1_specific_completed_violates_not",
                variationId = 1,
                prefs = VAR1_BASE_PASSING_PREFS + ("252_vwo_surveyCompleted" to "true"),
                customVariables = VAR1_CUSTOM,
                expected = false,
            ),
            Scenario(
                name = "var1_submitted_0_violates_not",
                variationId = 1,
                prefs = VAR1_BASE_PASSING_PREFS + ("252_vwo_surveyQuestionSubmitted_1782" to "0"),
                customVariables = VAR1_CUSTOM,
                expected = false,
            ),
            Scenario(
                name = "var1_empty_prefs",
                variationId = 1,
                prefs = emptyMap(),
                customVariables = VAR1_CUSTOM,
                expected = false,
            ),
            // --- Variation 2: pulseRolloutPositive ---
            Scenario(
                name = "var2_all_specific_keys",
                variationId = 2,
                prefs = mapOf(
                    "252_vwo_surveyQuestionSubmitted_1782" to "1",
                    "252_vwo_surveyDisplayed" to "true",
                    "252_vwo_surveyQuestionDisplayed_1782" to "true",
                    "252_vwo_surveyQuestionAttempted_1782" to "true",
                ),
                expected = true,
            ),
            Scenario(
                name = "var2_missing_displayed",
                variationId = 2,
                prefs = mapOf(
                    "252_vwo_surveyQuestionSubmitted_1782" to "1",
                    "252_vwo_surveyQuestionDisplayed_1782" to "true",
                    "252_vwo_surveyQuestionAttempted_1782" to "true",
                ),
                expected = false,
            ),
            Scenario(
                name = "var2_submitted_is_zero",
                variationId = 2,
                prefs = mapOf(
                    "252_vwo_surveyQuestionSubmitted_1782" to "0",
                    "252_vwo_surveyDisplayed" to "true",
                    "252_vwo_surveyQuestionDisplayed_1782" to "true",
                    "252_vwo_surveyQuestionAttempted_1782" to "true",
                ),
                expected = false,
            ),
            // --- Variation 3: anySurveyConditionsDsl ---
            Scenario(
                name = "var3_both_any_survey_keys",
                variationId = 3,
                prefs = mapOf(
                    "${ANY_SURVEY_ID}_vwo_surveyReachedThankyou" to "true",
                    "${ANY_SURVEY_ID}_vwo_surveyDisplayed" to "true",
                ),
                expected = true,
            ),
            Scenario(
                name = "var3_only_thankyou",
                variationId = 3,
                prefs = mapOf("${ANY_SURVEY_ID}_vwo_surveyReachedThankyou" to "true"),
                expected = false,
            ),
            Scenario(
                name = "var3_only_displayed",
                variationId = 3,
                prefs = mapOf("${ANY_SURVEY_ID}_vwo_surveyDisplayed" to "true"),
                expected = false,
            ),
            // --- Variation 4: anyQuestionConditionsDsl ---
            Scenario(
                name = "var4_wildcard_and_any_question",
                variationId = 4,
                prefs = mapOf(
                    "252_vwo_surveyQuestionSubmitted_1783" to "prefix this is multi line suffix",
                    "252_vwo_surveyQuestionDisplayed" to "true",
                    "252_vwo_surveyQuestionSubmitted_1784" to "yes this is a single line ok",
                ),
                expected = true,
            ),
            Scenario(
                name = "var4_wildcard_miss",
                variationId = 4,
                prefs = mapOf(
                    "252_vwo_surveyQuestionSubmitted_1783" to "completely different text",
                    "252_vwo_surveyQuestionDisplayed" to "true",
                    "252_vwo_surveyQuestionSubmitted_1784" to "yes this is a single line ok",
                ),
                expected = false,
            ),
            Scenario(
                name = "var4_any_question_key_missing",
                variationId = 4,
                prefs = mapOf(
                    "252_vwo_surveyQuestionSubmitted_1783" to "prefix this is multi line suffix",
                    "252_vwo_surveyQuestionSubmitted_1784" to "yes this is a single line ok",
                ),
                expected = false,
            ),
        )
    }
}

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
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.wingify.ServiceContainer
import com.wingify.WingifyClient
import com.wingify.models.user.WingifyInitOptions
import com.wingify.models.user.WingifyUserContext
import com.wingify.constants.Constants.PREFS_NAME
import com.wingify.packages.segmentation_evaluator.enums.SegmentOperatorValueEnum
import com.wingify.packages.segmentation_evaluator.evaluators.SegmentEvaluator
import com.wingify.providers.StorageProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.ref.WeakReference

/**
 * End-to-end segment evaluation for the 4 variation survey DSL fixtures from v2-pull.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class SegmentEvaluatorSurveySegmentTest {

    private lateinit var context: Context
    private lateinit var serviceContainer: ServiceContainer
    private lateinit var evaluator: SegmentEvaluator
    private lateinit var userContext: WingifyUserContext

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
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()

        userContext = WingifyUserContext().apply { id = USER_ID }
        evaluator = SegmentEvaluator(serviceContainer).apply { this.context = userContext }
    }

    @Test
    fun fromValueOrNull_returnsNullForSurveyKeysAndKnownForOperators() {
        assertNull(SegmentOperatorValueEnum.fromValueOrNull("vwo_surveyDisplayed"))
        assertNull(SegmentOperatorValueEnum.fromValueOrNull("252_vwo_surveyClosed"))
        assertEquals(SegmentOperatorValueEnum.AND, SegmentOperatorValueEnum.fromValueOrNull("and"))
        assertEquals(SegmentOperatorValueEnum.OR, SegmentOperatorValueEnum.fromValueOrNull("or"))
        assertEquals(
            SegmentOperatorValueEnum.CUSTOM_VARIABLE,
            SegmentOperatorValueEnum.fromValueOrNull("custom_variable"),
        )
    }

    @Test
    fun variation1_rolloutRule1_matchesWhenCustomVarAndSurveyPrefsSatisfyTree() {
        seedInsightsSurveyPrefs(
            mapOf(
                "${USER_ID}_${ANY_SURVEY_ID}_vwo_surveyDisplayed" to "true",
                "${USER_ID}_${ANY_SURVEY_ID}_vwo_surveyCompleted" to "true",
                "${USER_ID}_252_vwo_surveyClosed" to "true",
                // not 252_vwo_surveyCompleted (NOT branch)
                "${USER_ID}_252_vwo_surveyQuestionAttempted_1780" to "true",
                "${USER_ID}_252_vwo_surveyQuestionDisplayed_1790" to "true",
                // submitted 1782 must NOT be 0 or 1
                "${USER_ID}_252_vwo_surveyQuestionSubmitted_1782" to "2",
            )
        )

        val dsl = read(VARIATION_1_ROLLOUT_RULE_1)
        val properties = mapOf("customVarKey" to "customVarValue")

        assertTrue(evaluator.isSegmentationValid(dsl, properties))
    }

    @Test
    fun variation1_rolloutRule1_failsWhenCustomVariableMissing() {
        seedInsightsSurveyPrefs(
            mapOf(
                "${USER_ID}_${ANY_SURVEY_ID}_vwo_surveyDisplayed" to "true",
                "${USER_ID}_${ANY_SURVEY_ID}_vwo_surveyCompleted" to "true",
                "${USER_ID}_252_vwo_surveyClosed" to "true",
                "${USER_ID}_252_vwo_surveyQuestionAttempted_1780" to "true",
                "${USER_ID}_252_vwo_surveyQuestionDisplayed_1790" to "true",
                "${USER_ID}_252_vwo_surveyQuestionSubmitted_1782" to "2",
            )
        )

        assertFalse(evaluator.isSegmentationValid(read(VARIATION_1_ROLLOUT_RULE_1), emptyMap()))
    }

    @Test
    fun variation1_rolloutRule1_failsWhenNotBranchIsViolated() {
        seedInsightsSurveyPrefs(
            mapOf(
                "${USER_ID}_${ANY_SURVEY_ID}_vwo_surveyDisplayed" to "true",
                "${USER_ID}_${ANY_SURVEY_ID}_vwo_surveyCompleted" to "true",
                "${USER_ID}_252_vwo_surveyClosed" to "true",
                "${USER_ID}_252_vwo_surveyCompleted" to "true", // violates NOT
                "${USER_ID}_252_vwo_surveyQuestionAttempted_1780" to "true",
                "${USER_ID}_252_vwo_surveyQuestionDisplayed_1790" to "true",
                "${USER_ID}_252_vwo_surveyQuestionSubmitted_1782" to "2",
            )
        )

        assertFalse(
            evaluator.isSegmentationValid(
                read(VARIATION_1_ROLLOUT_RULE_1),
                mapOf("customVarKey" to "customVarValue"),
            )
        )
    }

    @Test
    fun variation2_pulseRolloutPositive_matchesSpecificSurveyIdKeys() {
        seedInsightsSurveyPrefs(
            mapOf(
                "${USER_ID}_252_vwo_surveyQuestionSubmitted_1782" to "1", // NOT 0 → true
                "${USER_ID}_252_vwo_surveyDisplayed" to "true",
                "${USER_ID}_252_vwo_surveyQuestionDisplayed_1782" to "true",
                "${USER_ID}_252_vwo_surveyQuestionAttempted_1782" to "true",
            )
        )

        assertTrue(evaluator.isSegmentationValid(read(VARIATION_2_PULSE_ROLLOUT_POSITIVE), emptyMap()))
    }

    @Test
    fun variation2_pulseRolloutPositive_failsWhenDisplayedMissing() {
        seedInsightsSurveyPrefs(
            mapOf(
                "${USER_ID}_252_vwo_surveyQuestionSubmitted_1782" to "1",
                "${USER_ID}_252_vwo_surveyQuestionDisplayed_1782" to "true",
                "${USER_ID}_252_vwo_surveyQuestionAttempted_1782" to "true",
            )
        )

        assertFalse(evaluator.isSegmentationValid(read(VARIATION_2_PULSE_ROLLOUT_POSITIVE), emptyMap()))
    }

    @Test
    fun variation3_anySurveyConditionsDsl_matchesAggregateAnySurveyKeys() {
        seedInsightsSurveyPrefs(
            mapOf(
                "${USER_ID}_${ANY_SURVEY_ID}_vwo_surveyReachedThankyou" to "true",
                "${USER_ID}_${ANY_SURVEY_ID}_vwo_surveyDisplayed" to "true",
            )
        )

        assertTrue(evaluator.isSegmentationValid(read(VARIATION_3_ANY_SURVEY), emptyMap()))
    }

    @Test
    fun variation3_anySurveyConditionsDsl_failsWhenOnlyOneAnyKeyPresent() {
        seedInsightsSurveyPrefs(
            mapOf("${USER_ID}_${ANY_SURVEY_ID}_vwo_surveyDisplayed" to "true")
        )

        assertFalse(evaluator.isSegmentationValid(read(VARIATION_3_ANY_SURVEY), emptyMap()))
    }

    @Test
    fun variation4_anyQuestionConditionsDsl_matchesAnyQuestionPlusWildcardText() {
        seedInsightsSurveyPrefs(
            mapOf(
                "${USER_ID}_252_vwo_surveyQuestionSubmitted_1783" to "hello this is multi line answer",
                "${USER_ID}_252_vwo_surveyQuestionDisplayed" to "true",
                "${USER_ID}_252_vwo_surveyQuestionSubmitted_1784" to "this is a single line text",
            )
        )

        assertTrue(evaluator.isSegmentationValid(read(VARIATION_4_ANY_QUESTION), emptyMap()))
    }

    @Test
    fun variation4_anyQuestionConditionsDsl_failsWhenWildcardDoesNotMatch() {
        seedInsightsSurveyPrefs(
            mapOf(
                "${USER_ID}_252_vwo_surveyQuestionSubmitted_1783" to "unrelated answer",
                "${USER_ID}_252_vwo_surveyQuestionDisplayed" to "true",
                "${USER_ID}_252_vwo_surveyQuestionSubmitted_1784" to "this is a single line text",
            )
        )

        assertFalse(evaluator.isSegmentationValid(read(VARIATION_4_ANY_QUESTION), emptyMap()))
    }

    @Test
    fun bareSurveyLeaf_evaluatesWithoutThrowing() {
        seedInsightsSurveyPrefs(mapOf("${USER_ID}_${ANY_SURVEY_ID}_vwo_surveyDisplayed" to "true"))

        assertTrue(
            evaluator.isSegmentationValid(
                read("""{"vwo_surveyDisplayed":true}"""),
                emptyMap(),
            )
        )
        assertFalse(
            evaluator.isSegmentationValid(
                read("""{"vwo_surveyCompleted":true}"""),
                emptyMap(),
            )
        )
    }

    @Test
    fun orOptionList_matchesAnyListedNumericSubmittedValue() {
        seedInsightsSurveyPrefs(
            mapOf("${USER_ID}_252_vwo_surveyQuestionSubmitted_1790" to "2")
        )
        val dsl = read(
            """
            {"or":[
              {"252_vwo_surveyQuestionSubmitted_1790":0},
              {"252_vwo_surveyQuestionSubmitted_1790":1},
              {"252_vwo_surveyQuestionSubmitted_1790":2}
            ]}
            """.trimIndent()
        )

        assertTrue(evaluator.isSegmentationValid(dsl, emptyMap()))
    }

    @Test
    fun surveyUnderCustomVariable_stillWorksViaPhase1Path() {
        seedInsightsSurveyPrefs(mapOf("${USER_ID}_252_vwo_surveyDisplayed" to "true"))
        val dsl = read("""{"custom_variable":{"252_vwo_surveyDisplayed":true}}""")

        assertTrue(evaluator.isSegmentationValid(dsl, emptyMap()))
    }

    @Test
    fun andOfDisplayedAndCompleted_readsSurveyPrefsAllOnce() {
        seedInsightsSurveyPrefs(
            mapOf(
                "${USER_ID}_${ANY_SURVEY_ID}_vwo_surveyDisplayed" to "true",
                "${USER_ID}_${ANY_SURVEY_ID}_vwo_surveyCompleted" to "true",
            )
        )
        val inner = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val counting = CountingSharedPreferences(inner)
        StorageProvider.contextRef = WeakReference(
            object : ContextWrapper(context) {
                override fun getSharedPreferences(
                    name: String?,
                    mode: Int,
                ): SharedPreferences {
                    return if (name == PREFS_NAME) counting
                    else super.getSharedPreferences(name, mode)
                }
            }
        )

        val dsl = read(
            """{"and":[{"vwo_surveyDisplayed":true},{"vwo_surveyCompleted":true}]}"""
        )
        assertTrue(evaluator.isSegmentationValid(dsl, emptyMap()))
        assertEquals(1, counting.getAllCount)
    }

    private fun seedInsightsSurveyPrefs(entries: Map<String, String>) {
        val editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
        entries.forEach { (key, value) -> editor.putString(key, value) }
        editor.commit()
    }

    private fun read(json: String) = WingifyClient.objectMapper.readTree(json)

    private class CountingSharedPreferences(
        private val inner: SharedPreferences,
    ) : SharedPreferences by inner {
        var getAllCount = 0
            private set

        override fun getAll(): MutableMap<String, *> {
            getAllCount++
            return inner.all
        }
    }

    companion object {
        private const val USER_ID = "nabin"

        // Insights writes per-survey keys. 999 is not survey 252, so the NOT on
        // 252_vwo_surveyCompleted stays false unless that specific key is seeded.
        private const val ANY_SURVEY_ID = "999"

        // Variation id=1 Rollout-rule-1 (from latest v2-pull)
        private val VARIATION_1_ROLLOUT_RULE_1 = """
            {"and":[
              {"or":[{"custom_variable":{"customVarKey":"customVarValue"}}]},
              {"and":[
                {"and":[
                  {"and":[
                    {"and":[
                      {"and":[
                        {"and":[
                          {"or":[{"vwo_surveyDisplayed":true}]},
                          {"or":[{"vwo_surveyCompleted":true}]}
                        ]},
                        {"or":[{"252_vwo_surveyClosed":true}]}
                      ]},
                      {"not":{"or":[{"252_vwo_surveyCompleted":true}]}}
                    ]},
                    {"or":[{"252_vwo_surveyQuestionAttempted_1780":true}]}
                  ]},
                  {"or":[{"252_vwo_surveyQuestionDisplayed_1790":true}]}
                ]},
                {"not":{"or":[
                  {"252_vwo_surveyQuestionSubmitted_1782":0},
                  {"252_vwo_surveyQuestionSubmitted_1782":1}
                ]}}
              ]}
            ]}
        """.trimIndent()

        // Variation id=2 pulseRolloutPositive
        private val VARIATION_2_PULSE_ROLLOUT_POSITIVE = """
            {"and":[
              {"not":{"or":[{"252_vwo_surveyQuestionSubmitted_1782":0}]}},
              {"and":[
                {"and":[
                  {"or":[{"252_vwo_surveyDisplayed":true}]},
                  {"or":[{"252_vwo_surveyQuestionDisplayed_1782":true}]}
                ]},
                {"or":[{"252_vwo_surveyQuestionAttempted_1782":true}]}
              ]}
            ]}
        """.trimIndent()

        // Variation id=3 anySurveyConditionsDsl
        private val VARIATION_3_ANY_SURVEY = """
            {"and":[
              {"or":[{"vwo_surveyReachedThankyou":true}]},
              {"or":[{"vwo_surveyDisplayed":true}]}
            ]}
        """.trimIndent()

        // Variation id=4 anyQuestionConditionsDsl
        private val VARIATION_4_ANY_QUESTION = """
            {"and":[
              {"or":[{"252_vwo_surveyQuestionSubmitted_1783":"wildcard(*this is multi line*)"}]},
              {"and":[
                {"or":[{"252_vwo_surveyQuestionDisplayed":true}]},
                {"or":[{"252_vwo_surveyQuestionSubmitted_1784":"wildcard(*this is a single line*)"}]}
              ]}
            ]}
        """.trimIndent()
    }
}

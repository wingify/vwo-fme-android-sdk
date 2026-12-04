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
import com.wingify.models.user.WingifyInitOptions
import com.wingify.models.user.WingifyUserContext
import com.wingify.constants.Constants.PREFS_NAME
import com.wingify.packages.segmentation_evaluator.evaluators.SurveyEventOperandEvaluator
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

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class SurveyEventOperandEvaluatorTest {

    private lateinit var context: Context
    private lateinit var serviceContainer: ServiceContainer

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
    }

    @Test
    fun isSurveyEventKey_matchesSpecificSurveyAndQuestionKeys() {
        val dslKeys = listOf(
            "376761_vwo_surveyAttempted",
            "376761_vwo_surveyQuestionAttempted_1783986",
            "376761_vwo_surveyDisplayed",
            "376761_vwo_surveyReachedThankyou",
            "376761_vwo_surveyClosed",
            "376761_vwo_surveyQuestionSubmitted_1783986",
            "376761_vwo_surveyQuestionDisplayed_1783989",
            "376761_vwo_surveyCompleted",
            "376761_vwo_surveyQuestionSubmitted_1783989",
            "376761_vwo_surveyQuestionDisplayed_1783986",
            "376761_vwo_surveyQuestionAttempted_1783989",
            // survey-scoped any-question (no questionId)
            "252_vwo_surveyQuestionDisplayed",
            "252_vwo_surveyQuestionAttempted",
            "252_vwo_surveyQuestionSubmitted",
        )
        dslKeys.forEach { assertTrue(it, SurveyEventOperandEvaluator.isSurveyEventKey(it)) }
    }

    @Test
    fun isSurveyEventKey_matchesAnySurveyKeysWithoutSurveyId() {
        val anySurveyKeys = listOf(
            "vwo_surveyDisplayed",
            "vwo_surveyAttempted",
            "vwo_surveyCompleted",
            "vwo_surveyClosed",
            "vwo_surveyReachedThankyou",
            "vwo_surveyQuestionDisplayed",
            "vwo_surveyQuestionAttempted",
            "vwo_surveyQuestionSubmitted",
        )
        anySurveyKeys.forEach { assertTrue(it, SurveyEventOperandEvaluator.isSurveyEventKey(it)) }
    }

    @Test
    fun isSurveyEventKey_rejectsNonSurveyAndUnknownEventNames() {
        assertFalse(SurveyEventOperandEvaluator.isSurveyEventKey("price"))
        assertFalse(SurveyEventOperandEvaluator.isSurveyEventKey("custom_variable"))
        assertFalse(SurveyEventOperandEvaluator.isSurveyEventKey("and"))
        assertFalse(SurveyEventOperandEvaluator.isSurveyEventKey("vwo_survey"))
        assertFalse(SurveyEventOperandEvaluator.isSurveyEventKey("vwo_surveyUnknown"))
        assertFalse(SurveyEventOperandEvaluator.isSurveyEventKey("252_vwo_surveyUnknown"))
        assertFalse(SurveyEventOperandEvaluator.isSurveyEventKey("252_vwo_surveyDisplayed_abc"))
        assertFalse(SurveyEventOperandEvaluator.isSurveyEventKey("252_vwo_surveyDisplayed_1783_extra"))
    }

    @Test
    fun expectedValueAsString_handlesBooleanNumberAndStringPrimitives() {
        assertEquals(
            "true",
            SurveyEventOperandEvaluator.expectedValueAsString(
                WingifyClient.objectMapper.readTree("true"),
            ),
        )
        assertEquals(
            "0",
            SurveyEventOperandEvaluator.expectedValueAsString(
                WingifyClient.objectMapper.readTree("0"),
            ),
        )
        assertEquals(
            "wildcard(*text*)",
            SurveyEventOperandEvaluator.expectedValueAsString(
                WingifyClient.objectMapper.readTree("\"wildcard(*text*)\""),
            ),
        )
    }

    @Test
    fun evaluate_returnsNullForNonSurveyCustomVariable() {
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val subDsl = WingifyClient.objectMapper.readTree("""{"price":"100"}""")

        assertNull(evaluator.evaluate(subDsl, emptyMap(), WingifyUserContext().apply { id = "nabin" }))
    }

    @Test
    fun evaluate_matchesBooleanSurveyEventsFromInsightsStorage() {
        seedInsightsSurveyPrefs(
            mapOf(
                "nabin_376761_vwo_surveyAttempted" to "true",
                "nabin_376761_vwo_surveyDisplayed" to "true",
                "nabin_376761_vwo_surveyReachedThankyou" to "true",
                "nabin_376761_vwo_surveyClosed" to "true",
                "nabin_376761_vwo_surveyCompleted" to "true",
                "nabin_376761_vwo_surveyQuestionAttempted_1783986" to "true",
                "nabin_376761_vwo_surveyQuestionDisplayed_1783989" to "true",
                "nabin_376761_vwo_surveyQuestionAttempted_1783989" to "true",
                "nabin_376761_vwo_surveyQuestionDisplayed_1783986" to "true",
            )
        )

        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val userContext = WingifyUserContext().apply { id = "nabin" }

        assertTrue(
            evaluator.evaluate(
                readDsl("""{"376761_vwo_surveyAttempted":true}"""),
                emptyMap(),
                userContext,
            )!!
        )
        assertTrue(
            evaluator.evaluate(
                readDsl("""{"376761_vwo_surveyQuestionAttempted_1783986":true}"""),
                emptyMap(),
                userContext,
            )!!
        )
        assertTrue(
            evaluator.evaluate(
                readDsl("""{"376761_vwo_surveyQuestionDisplayed_1783989":true}"""),
                emptyMap(),
                userContext,
            )!!
        )
    }

    @Test
    fun evaluate_specificQuestionSubmitted_booleanMatchesOnlyOtherAnswer() {
        // Exact values captured from the survey1 flow on device, one entry per question type.
        // Run A answered every question with "Other"; Run B answered plain options only.
        val runAOther = mapOf(
            "1888" to """[{"id":0,"value":"RadioOther"}]""",     // radio
            "1889" to """[{"id":0,"value":"CheckboxOther"}]""",  // checkbox
            "1890" to """["9"]""",                              // NPS has no Other option
            "1891" to """[{"id":0,"value":"DropOther"}]""",      // dropdown
            "1892" to """[{"id":0,"value":"MultiOther"}]""",     // multiselect
        )
        val runBPlain = mapOf(
            "1888" to """["1"]""",
            "1889" to """["1"]""",
            "1890" to """["3"]""",
            "1891" to """["1"]""",
            "1892" to """["1"]""",
        )
        val question = "273_vwo_surveyQuestionSubmitted"

        fun evaluateAll(answers: Map<String, String>): Map<String, Boolean> {
            seedInsightsSurveyPrefs(answers.mapKeys { "nabin1_${question}_${it.key}" })
            val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
            val user = WingifyUserContext().apply { id = "nabin1" }
            return answers.keys.associateWith { qId ->
                evaluator.evaluate(readDsl("""{"${question}_$qId":true}"""), emptyMap(), user)!!
            }
        }

        // Other answered → true for the four question types that have an Other option.
        val other = evaluateAll(runAOther)
        listOf("1888", "1889", "1891", "1892").forEach { qId ->
            assertTrue("Other answer must match on question $qId", other.getValue(qId))
        }

        // Plain options only → never satisfies an Other condition.
        evaluateAll(runBPlain).forEach { (qId, matched) ->
            assertFalse("Plain option must not match Other on $qId", matched)
        }

        // NPS never becomes an Other answer, so `true` must not match it in either run.
        assertFalse("NPS must not match an Other condition", other.getValue("1890"))
    }

    @Test
    fun evaluate_specificQuestionSubmitted_plainOptionStillMatchesItsId() {
        seedInsightsSurveyPrefs(
            mapOf("nabin1_273_vwo_surveyQuestionSubmitted_1888" to """["1"]""")
        )
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val user = WingifyUserContext().apply { id = "nabin1" }
        val question = "273_vwo_surveyQuestionSubmitted"

        assertTrue(evaluator.evaluate(readDsl("""{"${question}_1888":"1"}"""), emptyMap(), user)!!)
        assertTrue(evaluator.evaluate(readDsl("""{"${question}_1888":1}"""), emptyMap(), user)!!)
        assertFalse(evaluator.evaluate(readDsl("""{"${question}_1888":true}"""), emptyMap(), user)!!)
    }

    @Test
    fun evaluate_anyQuestionSubmitted_matchesPerQuestionStoredKeys() {
        // Insights stores per-question answers, not the aggregate `255_vwo_surveyQuestionSubmitted`.
        seedInsightsSurveyPrefs(
            mapOf(
                "nabin1_255_vwo_surveyQuestionSubmitted_1808" to "[\"test\"]",
                "nabin1_255_vwo_surveyQuestionSubmitted_1807" to "[\"2\"]",
            )
        )
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val user = WingifyUserContext().apply { id = "nabin1" }

        assertTrue(
            evaluator.evaluate(
                readDsl("""{"255_vwo_surveyQuestionSubmitted":true}"""),
                emptyMap(),
                user,
            )!!
        )
        assertTrue(
            evaluator.evaluate(
                readDsl("""{"255_vwo_surveyQuestionSubmitted":2}"""),
                emptyMap(),
                user,
            )!!
        )
        assertTrue(
            evaluator.evaluate(
                readDsl("""{"255_vwo_surveyQuestionSubmitted":"wildcard(*test*)"}"""),
                emptyMap(),
                user,
            )!!
        )
        // `1` is an option id, not presence — stored answers are ["test"] and ["2"], not ["1"].
        assertFalse(
            evaluator.evaluate(
                readDsl("""{"255_vwo_surveyQuestionSubmitted":1}"""),
                emptyMap(),
                user,
            )!!
        )
        // Specific other question / other survey / other user must not match this Any-question leaf.
        assertFalse(
            evaluator.evaluate(
                readDsl("""{"255_vwo_surveyQuestionSubmitted_1813":true}"""),
                emptyMap(),
                user,
            )!!
        )
        assertFalse(
            evaluator.evaluate(
                readDsl("""{"256_vwo_surveyQuestionSubmitted":true}"""),
                emptyMap(),
                user,
            )!!
        )
        assertFalse(
            evaluator.evaluate(
                readDsl("""{"255_vwo_surveyQuestionSubmitted":true}"""),
                emptyMap(),
                WingifyUserContext().apply { id = "other" },
            )!!
        )
    }

    @Test
    fun evaluate_anySurveyDisplayed_matchesPerSurveyStoredKey() {
        // Insights writes `{surveyId}_vwo_surveyDisplayed`; DSL `vwo_surveyDisplayed` is Any survey.
        seedInsightsSurveyPrefs(
            mapOf("nabin1_255_vwo_surveyDisplayed" to "true")
        )
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)

        assertTrue(
            evaluator.evaluate(
                readDsl("""{"vwo_surveyDisplayed":true}"""),
                emptyMap(),
                WingifyUserContext().apply { id = "nabin1" },
            )!!
        )
        assertFalse(
            evaluator.evaluate(
                readDsl("""{"256_vwo_surveyDisplayed":true}"""),
                emptyMap(),
                WingifyUserContext().apply { id = "nabin1" },
            )!!
        )
        assertFalse(
            evaluator.evaluate(
                readDsl("""{"vwo_surveyDisplayed":true}"""),
                emptyMap(),
                WingifyUserContext().apply { id = "other" },
            )!!
        )
    }

    @Test
    fun evaluate_anyQuestionDisplayedAndAttempted_isolatesSurveyUserAndQuestion() {
        // Displayed/Attempted are stored as "true" on per-question keys, not an aggregate key.
        seedInsightsSurveyPrefs(
            mapOf(
                "nabin1_255_vwo_surveyQuestionDisplayed_1808" to "true",
                "nabin1_255_vwo_surveyQuestionAttempted_1808" to "true",
            )
        )
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val user = WingifyUserContext().apply { id = "nabin1" }

        assertTrue(
            evaluator.evaluate(
                readDsl("""{"255_vwo_surveyQuestionDisplayed":true}"""),
                emptyMap(),
                user,
            )!!
        )
        assertTrue(
            evaluator.evaluate(
                readDsl("""{"255_vwo_surveyQuestionAttempted":true}"""),
                emptyMap(),
                user,
            )!!
        )
        assertFalse(
            evaluator.evaluate(
                readDsl("""{"255_vwo_surveyQuestionDisplayed_1813":true}"""),
                emptyMap(),
                user,
            )!!
        )
        assertFalse(
            evaluator.evaluate(
                readDsl("""{"256_vwo_surveyQuestionDisplayed":true}"""),
                emptyMap(),
                user,
            )!!
        )
        assertFalse(
            evaluator.evaluate(
                readDsl("""{"255_vwo_surveyQuestionAttempted":true}"""),
                emptyMap(),
                WingifyUserContext().apply { id = "other" },
            )!!
        )
    }

    @Test
    fun evaluate_matchesAnySurveyAndAnyQuestionAggregateKeys() {
        seedInsightsSurveyPrefs(
            mapOf(
                "nabin_vwo_surveyDisplayed" to "true",
                "nabin_252_vwo_surveyQuestionDisplayed" to "true",
            )
        )
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val userContext = WingifyUserContext().apply { id = "nabin" }

        assertTrue(
            evaluator.evaluate(
                readDsl("""{"vwo_surveyDisplayed":true}"""),
                emptyMap(),
                userContext,
            )!!
        )
        assertTrue(
            evaluator.evaluate(
                readDsl("""{"252_vwo_surveyQuestionDisplayed":true}"""),
                emptyMap(),
                userContext,
            )!!
        )
    }

    @Test
    fun evaluate_questionDisplayed_trueMatchesPresence_oneDoesNot() {
        seedInsightsSurveyPrefs(
            mapOf("nabin_252_vwo_surveyQuestionDisplayed_1790" to "true")
        )
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val user = WingifyUserContext().apply { id = "nabin" }

        assertTrue(
            evaluator.evaluate(
                readDsl("""{"252_vwo_surveyQuestionDisplayed_1790":true}"""),
                emptyMap(),
                user,
            )!!
        )
        assertFalse(
            evaluator.evaluate(
                readDsl("""{"252_vwo_surveyQuestionDisplayed_1790":1}"""),
                emptyMap(),
                user,
            )!!
        )
        assertFalse(
            evaluator.evaluate(
                readDsl("""{"252_vwo_surveyQuestionDisplayed_1790":0}"""),
                emptyMap(),
                user,
            )!!
        )
    }

    @Test
    fun evaluate_displayedAndAttempted_booleanMatchesInsightsPresence() {
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val user = WingifyUserContext().apply { id = "nabin1" }

        listOf(
            "255_vwo_surveyDisplayed",
            "255_vwo_surveyAttempted",
            "255_vwo_surveyQuestionDisplayed_1807",
            "255_vwo_surveyQuestionAttempted_1807",
        ).forEach { dslKey ->
            seedInsightsSurveyPrefs(mapOf("nabin1_$dslKey" to "true"))
            assertTrue(dslKey, evaluator.evaluate(readDsl("""{"$dslKey":true}"""), emptyMap(), user)!!)
            assertFalse(dslKey, evaluator.evaluate(readDsl("""{"$dslKey":false}"""), emptyMap(), user)!!)
            assertFalse(dslKey, evaluator.evaluate(readDsl("""{"$dslKey":1}"""), emptyMap(), user)!!)
            assertFalse(dslKey, evaluator.evaluate(readDsl("""{"$dslKey":0}"""), emptyMap(), user)!!)
        }
    }

    @Test
    fun evaluate_displayedAndAttempted_falseMatchesWhenInsightsKeyAbsent() {
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val user = WingifyUserContext().apply { id = "nabin1" }

        assertTrue(
            evaluator.evaluate(
                readDsl("""{"255_vwo_surveyDisplayed":false}"""),
                emptyMap(),
                user,
            )!!
        )
        assertFalse(
            evaluator.evaluate(
                readDsl("""{"255_vwo_surveyDisplayed":true}"""),
                emptyMap(),
                user,
            )!!
        )
    }

    @Test
    fun evaluate_displayedAndAttempted_rejectsNonBoolean() {
        // 1 / 2 / 3 / string "true" / wildcard are not JSON booleans — fail.
        seedInsightsSurveyPrefs(
            mapOf(
                "nabin1_255_vwo_surveyQuestionDisplayed_1807" to "true",
                "nabin1_255_vwo_surveyQuestionAttempted_1807" to "true",
            )
        )
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val user = WingifyUserContext().apply { id = "nabin1" }

        listOf(
            """{"255_vwo_surveyQuestionDisplayed_1807":1}""",
            """{"255_vwo_surveyQuestionDisplayed_1807":2}""",
            """{"255_vwo_surveyQuestionDisplayed_1807":"true"}""",
            """{"255_vwo_surveyQuestionDisplayed_1807":"wildcard(*true*)"}""",
            """{"255_vwo_surveyQuestionAttempted_1807":3}""",
        ).forEach { dsl ->
            assertFalse(dsl, evaluator.evaluate(readDsl(dsl), emptyMap(), user)!!)
        }
        // Submitted still matches the stored answer, not 1/0 presence.
        seedInsightsSurveyPrefs(
            mapOf("nabin1_255_vwo_surveyQuestionSubmitted_1807" to "[\"2\"]")
        )
        assertTrue(
            evaluator.evaluate(
                readDsl("""{"255_vwo_surveyQuestionSubmitted_1807":2}"""),
                emptyMap(),
                user,
            )!!
        )
    }

    @Test
    fun evaluate_matchesQuestionSubmittedJsonArrayValue() {
        seedInsightsSurveyPrefs(
            mapOf(
                "nabin_376761_vwo_surveyQuestionSubmitted_1783986" to "[\"1\"]",
                "nabin_376761_vwo_surveyQuestionSubmitted_1783989" to "[\"2\"]",
            )
        )

        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val userContext = WingifyUserContext().apply { id = "nabin" }

        assertTrue(
            evaluator.evaluate(
                readDsl("""{"376761_vwo_surveyQuestionSubmitted_1783986":"[\"1\"]"}"""),
                emptyMap(),
                userContext,
            )!!
        )
        assertTrue(
            evaluator.evaluate(
                readDsl("""{"376761_vwo_surveyQuestionSubmitted_1783989":"2"}"""),
                emptyMap(),
                userContext,
            )!!
        )
        assertTrue(
            evaluator.evaluate(
                readDsl("""{"376761_vwo_surveyQuestionSubmitted_1783986":"wildcard(*1*)"}"""),
                emptyMap(),
                userContext,
            )!!
        )
    }

    @Test
    fun evaluate_matchesCommaInsideJsonArrayElement_notFragments() {
        // Insights writes the per-question key. DSL may target that question or any question in the survey.
        seedInsightsSurveyPrefs(
            mapOf("nabin_252_vwo_surveyQuestionSubmitted_1790" to """["New York, NY"]""")
        )
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val user = WingifyUserContext().apply { id = "nabin" }

        listOf(
            "252_vwo_surveyQuestionSubmitted_1790",
            "252_vwo_surveyQuestionSubmitted",
        ).forEach { dslKey ->
            assertTrue(dslKey, matches(evaluator, user, dslKey, "New York, NY"))
            assertTrue(dslKey, matches(evaluator, user, dslKey, "new york, ny"))
            assertFalse(dslKey, matches(evaluator, user, dslKey, "New York"))
            assertFalse(dslKey, matches(evaluator, user, dslKey, "NY"))
        }
    }

    @Test
    fun evaluate_matchesEachJsonArrayElementWhenOneContainsComma() {
        seedInsightsSurveyPrefs(
            mapOf(
                "nabin_252_vwo_surveyQuestionSubmitted_1790" to
                    """["New York, NY","Boston, MA"]""",
            )
        )
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val user = WingifyUserContext().apply { id = "nabin" }
        val dslKey = "252_vwo_surveyQuestionSubmitted_1790"

        assertTrue(matches(evaluator, user, dslKey, "New York, NY"))
        assertTrue(matches(evaluator, user, dslKey, "Boston, MA"))
        assertFalse(matches(evaluator, user, dslKey, "NY"))
        assertFalse(matches(evaluator, user, dslKey, "Boston"))
    }

    @Test
    fun evaluate_jsonArrayMatch_trimsWhitespaceAroundElements() {
        seedInsightsSurveyPrefs(
            mapOf(
                "nabin_252_vwo_surveyQuestionSubmitted_1790" to
                    """[ "New York, NY" , "2" ]""",
            )
        )
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val user = WingifyUserContext().apply { id = "nabin" }
        val dslKey = "252_vwo_surveyQuestionSubmitted_1790"

        assertTrue(matches(evaluator, user, dslKey, "New York, NY"))
        assertTrue(matches(evaluator, user, dslKey, "2"))
        assertTrue(matches(evaluator, user, dslKey, "  New York, NY  "))
    }

    @Test
    fun evaluate_jsonArrayMatch_keepsCommaInsideEscapedQuotes() {
        seedInsightsSurveyPrefs(
            mapOf(
                "nabin_252_vwo_surveyQuestionSubmitted_1790" to
                    """["say \"hi\", there"]""",
            )
        )
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val user = WingifyUserContext().apply { id = "nabin" }

        assertTrue(
            matches(
                evaluator,
                user,
                "252_vwo_surveyQuestionSubmitted_1790",
                "say \"hi\", there",
            )
        )
        assertFalse(
            matches(evaluator, user, "252_vwo_surveyQuestionSubmitted_1790", "there")
        )
    }

    @Test
    fun evaluate_jsonArrayMatch_matchesUnquotedNumericElements() {
        seedInsightsSurveyPrefs(
            mapOf("nabin_252_vwo_surveyQuestionSubmitted_1790" to "[1,2]")
        )
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val user = WingifyUserContext().apply { id = "nabin" }
        val dslKey = "252_vwo_surveyQuestionSubmitted_1790"

        assertTrue(matches(evaluator, user, dslKey, "1"))
        assertTrue(matches(evaluator, user, dslKey, "2"))
        assertTrue(
            evaluator.evaluate(readDsl("""{"$dslKey":1}"""), emptyMap(), user)!!
        )
        assertTrue(
            evaluator.evaluate(readDsl("""{"$dslKey":2}"""), emptyMap(), user)!!
        )
        assertFalse(matches(evaluator, user, dslKey, "12"))
    }

    @Test
    fun evaluate_questionSubmitted_gt_matchesJsonArrayOpinionScaleRating() {
        seedInsightsSurveyPrefs(
            mapOf("nabin_252_vwo_surveyQuestionSubmitted_1790" to """["4"]""")
        )
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val user = WingifyUserContext().apply { id = "nabin" }
        val dslKey = "252_vwo_surveyQuestionSubmitted_1790"

        assertTrue(
            "Rating 4 should satisfy gt(3)",
            matches(evaluator, user, dslKey, "gt(3)"),
        )
        assertFalse(
            "Rating 4 should not satisfy gt(4)",
            matches(evaluator, user, dslKey, "gt(4)"),
        )
        assertFalse(
            "Rating 4 should not satisfy gt(5)",
            matches(evaluator, user, dslKey, "gt(5)"),
        )
    }

    @Test
    fun evaluate_questionSubmitted_gt_matchesPlainScalarStoredRating() {
        seedInsightsSurveyPrefs(
            mapOf("nabin_252_vwo_surveyQuestionSubmitted_1790" to "4")
        )
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val user = WingifyUserContext().apply { id = "nabin" }
        val dslKey = "252_vwo_surveyQuestionSubmitted_1790"

        assertTrue(matches(evaluator, user, dslKey, "gt(3)"))
        assertFalse(matches(evaluator, user, dslKey, "gt(4)"))
    }

    @Test
    fun evaluate_questionSubmitted_gte_matchesJsonArrayAtBoundary() {
        seedInsightsSurveyPrefs(
            mapOf("nabin_252_vwo_surveyQuestionSubmitted_1790" to """["3"]""")
        )
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val user = WingifyUserContext().apply { id = "nabin" }
        val dslKey = "252_vwo_surveyQuestionSubmitted_1790"

        assertTrue(matches(evaluator, user, dslKey, "gte(3)"))
        assertFalse(matches(evaluator, user, dslKey, "gt(3)"))
    }

    @Test
    fun evaluate_questionSubmitted_lt_matchesJsonArrayOpinionScaleRating() {
        seedInsightsSurveyPrefs(
            mapOf("nabin_252_vwo_surveyQuestionSubmitted_1790" to """["2"]""")
        )
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val user = WingifyUserContext().apply { id = "nabin" }
        val dslKey = "252_vwo_surveyQuestionSubmitted_1790"

        assertTrue(
            "Rating 2 should satisfy lt(3)",
            matches(evaluator, user, dslKey, "lt(3)"),
        )
        assertFalse(
            "Rating 2 should not satisfy lt(2)",
            matches(evaluator, user, dslKey, "lt(2)"),
        )
        assertFalse(
            "Rating 2 should not satisfy lt(1)",
            matches(evaluator, user, dslKey, "lt(1)"),
        )
    }

    @Test
    fun evaluate_questionSubmitted_lt_matchesPlainScalarStoredRating() {
        seedInsightsSurveyPrefs(
            mapOf("nabin_252_vwo_surveyQuestionSubmitted_1790" to "2")
        )
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val user = WingifyUserContext().apply { id = "nabin" }
        val dslKey = "252_vwo_surveyQuestionSubmitted_1790"

        assertTrue(matches(evaluator, user, dslKey, "lt(3)"))
        assertFalse(matches(evaluator, user, dslKey, "lt(2)"))
    }

    @Test
    fun evaluate_questionSubmitted_lte_matchesJsonArrayAtBoundary() {
        seedInsightsSurveyPrefs(
            mapOf("nabin_252_vwo_surveyQuestionSubmitted_1790" to """["3"]""")
        )
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val user = WingifyUserContext().apply { id = "nabin" }
        val dslKey = "252_vwo_surveyQuestionSubmitted_1790"

        assertTrue(matches(evaluator, user, dslKey, "lte(3)"))
        assertFalse(matches(evaluator, user, dslKey, "lt(3)"))
    }

    @Test
    fun evaluate_wildcardMatchesCommaAnswerOnRawStoredString() {
        seedInsightsSurveyPrefs(
            mapOf("nabin_252_vwo_surveyQuestionSubmitted_1790" to """["New York, NY"]""")
        )
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)

        assertTrue(
            matches(
                evaluator,
                WingifyUserContext().apply { id = "nabin" },
                "252_vwo_surveyQuestionSubmitted_1790",
                "wildcard(*New York, NY*)",
            )
        )
    }

    @Test
    fun evaluate_jsonArrayMatch_matchesOtherOptionObjectValue() {
        // Values captured from the survey1 flow on device: every "Other" answer is an object.
        seedInsightsSurveyPrefs(
            mapOf(
                // radio
                "nabin_273_vwo_surveyQuestionSubmitted_1888" to
                    """[{"id":0,"value":"MyCustomText"}]""",
                // checkbox: plain option plus Other
                "nabin_273_vwo_surveyQuestionSubmitted_1889" to
                    """["1",{"id":0,"value":"CBOtherText"}]""",
                // dropdown
                "nabin_273_vwo_surveyQuestionSubmitted_1891" to
                    """[{"id":0,"value":"DPOtherText"}]""",
                // multiselect: plain option plus Other
                "nabin_273_vwo_surveyQuestionSubmitted_1892" to
                    """["2",{"id":0,"value":"MSLOtherText"}]""",
            )
        )
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val user = WingifyUserContext().apply { id = "nabin" }

        val question = "273_vwo_surveyQuestionSubmitted"
        assertTrue(matches(evaluator, user, "${question}_1888", "MyCustomText"))
        assertTrue(matches(evaluator, user, "${question}_1888", "wildcard(*Custom*)"))
        assertTrue(matches(evaluator, user, "${question}_1889", "CBOtherText"))
        assertTrue(matches(evaluator, user, "${question}_1891", "DPOtherText"))
        assertTrue(matches(evaluator, user, "${question}_1892", "MSLOtherText"))

        // Other's id is always 0; matching it would let option id 0 select the typed answer.
        assertFalse(matches(evaluator, user, "${question}_1888", "0"))
        assertFalse(matches(evaluator, user, "${question}_1892", "0"))

        // Plain options in the same array still match.
        assertTrue(matches(evaluator, user, "${question}_1889", "1"))
        assertTrue(matches(evaluator, user, "${question}_1892", "2"))
    }

    @Test
    fun evaluate_jsonArrayMatch_matchesEveryPrimitiveElementKind() {
        val dslKey = "252_vwo_surveyQuestionSubmitted_1790"
        val cases = listOf(
            "string" to ("""["text"]""" to "text"),
            "number" to ("""[7]""" to "7"),
            "number against quoted DSL" to ("""[7]""" to "\"7\""),
            "boolean" to ("""[true]""" to "true"),
            "case-insensitive" to ("""["Yes"]""" to "yes"),
            "empty string" to ("""[""]""" to ""),
        )

        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val user = WingifyUserContext().apply { id = "nabin" }
        cases.forEach { (label, case) ->
            val (stored, expected) = case
            seedInsightsSurveyPrefs(mapOf("nabin_$dslKey" to stored))
            assertTrue(label, matches(evaluator, user, dslKey, expected))
        }
    }

    @Test
    fun evaluate_jsonArrayMatch_ignoresElementsThatCarryNoAnswerText() {
        val dslKey = "252_vwo_surveyQuestionSubmitted_1790"
        // Non-answer JSON shapes must not match, and must not throw.
        val storedValues = listOf(
            """[{"id":5}]""",
            """[{"id":0}]""",
            """[{"id":0,"value":null}]""",
            """[{"id":0,"value":{"text":"other text"}}]""",
            """[{"id":0,"value":["other text"]}]""",
            """[null]""",
            """[[["other text"]]]""",
            """[{}]""",
            """[]""",
        )

        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val user = WingifyUserContext().apply { id = "nabin" }
        storedValues.forEach { stored ->
            seedInsightsSurveyPrefs(mapOf("nabin_$dslKey" to stored))
            assertFalse(stored, matches(evaluator, user, dslKey, "other text"))
            assertFalse(stored, matches(evaluator, user, dslKey, "5"))
            assertFalse(stored, matches(evaluator, user, dslKey, "null"))
        }
    }

    @Test
    fun evaluate_jsonArrayMatch_matchesNestedOtherElementInsideMixedArray() {
        val dslKey = "252_vwo_surveyQuestionSubmitted_1790"
        seedInsightsSurveyPrefs(
            mapOf(
                "nabin_$dslKey" to
                    """[{"id":0,"value":{"text":"nested"}},"2",{"id":0,"value":"flat"}]"""
            )
        )
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val user = WingifyUserContext().apply { id = "nabin" }

        assertTrue(matches(evaluator, user, dslKey, "flat"))
        assertTrue(matches(evaluator, user, dslKey, "2"))
        assertFalse(matches(evaluator, user, dslKey, "nested"))
    }

    @Test
    fun evaluate_jsonArrayMatch_returnsFalseForMalformedEmptyOrNonArray() {
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
        val user = WingifyUserContext().apply { id = "nabin" }
        val dslKey = "252_vwo_surveyQuestionSubmitted_1790"
        val storedValues = listOf(
            "[New York, NY]",
            "[]",
            """{"city":"New York, NY"}""",
            "plain",
        )

        storedValues.forEach { stored ->
            seedInsightsSurveyPrefs(mapOf("nabin_$dslKey" to stored))
            assertFalse(stored, matches(evaluator, user, dslKey, "New York, NY"))
            assertFalse(stored, matches(evaluator, user, dslKey, "NY"))
        }
    }

    @Test
    fun evaluate_buildsStorageKeyAsUserIdSurveyIdEventNameQuestionId() {
        seedInsightsSurveyPrefs(mapOf("nabin_376761_vwo_surveyDisplayed" to "true"))

        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)

        assertEquals(
            true,
            evaluator.evaluate(
                readDsl("""{"376761_vwo_surveyDisplayed":true}"""),
                emptyMap(),
                WingifyUserContext().apply { id = "nabin" },
            ),
        )
        assertFalse(
            evaluator.evaluate(
                readDsl("""{"376761_vwo_surveyDisplayed":true}"""),
                emptyMap(),
                WingifyUserContext().apply { id = "other-user" },
            )!!
        )
    }

    @Test
    fun evaluate_readsPrefsFromStorageProviderWhenContextNotInjected() {
        seedInsightsSurveyPrefs(mapOf("nabin_376761_vwo_surveyDisplayed" to "true"))

        val evaluator = SurveyEventOperandEvaluator(serviceContainer)

        assertEquals(
            true,
            evaluator.evaluate(
                readDsl("""{"376761_vwo_surveyDisplayed":true}"""),
                emptyMap(),
                WingifyUserContext().apply { id = "nabin" },
            ),
        )
    }

    @Test
    fun evaluate_returnsFalseWhenSurveyEventNotStored() {
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)

        assertFalse(
            evaluator.evaluate(
                readDsl("""{"376761_vwo_surveyDisplayed":true}"""),
                emptyMap(),
                WingifyUserContext().apply { id = "nabin" },
            )!!
        )
    }

    @Test
    fun evaluate_returnsFalseWhenUserIdMissing() {
        seedInsightsSurveyPrefs(mapOf("nabin_376761_vwo_surveyDisplayed" to "true"))
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)

        assertFalse(
            evaluator.evaluate(
                readDsl("""{"376761_vwo_surveyDisplayed":true}"""),
                emptyMap(),
                null,
            )!!
        )
        assertFalse(
            evaluator.evaluate(
                readDsl("""{"376761_vwo_surveyDisplayed":true}"""),
                emptyMap(),
                WingifyUserContext().apply { id = "   " },
            )!!
        )
    }

    @Test
    fun evaluate_fallsBackToVwoUserIdWhenContextIdMissing() {
        seedInsightsSurveyPrefs(mapOf("nabin_376761_vwo_surveyDisplayed" to "true"))

        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)

        assertTrue(
            evaluator.evaluate(
                readDsl("""{"376761_vwo_surveyDisplayed":true}"""),
                mapOf("_vwoUserId" to "nabin"),
                null,
            )!!
        )
    }

    @Test
    fun evaluate_jsonArrayMatch_returnsFalseWhenStoredIsNotArray() {
        seedInsightsSurveyPrefs(
            mapOf("nabin_252_vwo_surveyQuestionSubmitted_1" to "plain")
        )
        val evaluator = SurveyEventOperandEvaluator(serviceContainer, context)

        // Equality fails; JSON-array branch also fails → false
        assertFalse(
            evaluator.evaluate(
                readDsl("""{"252_vwo_surveyQuestionSubmitted_1":"other"}"""),
                emptyMap(),
                WingifyUserContext().apply { id = "nabin" },
            )!!
        )
    }

    private fun seedInsightsSurveyPrefs(entries: Map<String, String>) {
        val editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
        entries.forEach { (key, value) -> editor.putString(key, value) }
        editor.commit()
    }

    private fun readDsl(json: String) = WingifyClient.objectMapper.readTree(json)

    private fun matches(
        evaluator: SurveyEventOperandEvaluator,
        user: WingifyUserContext,
        dslKey: String,
        expected: String,
    ): Boolean {
        val escaped = expected.replace("\\", "\\\\").replace("\"", "\\\"")
        return evaluator.evaluate(
            readDsl("""{"$dslKey":"$escaped"}"""),
            emptyMap(),
            user,
        )!!
    }
}

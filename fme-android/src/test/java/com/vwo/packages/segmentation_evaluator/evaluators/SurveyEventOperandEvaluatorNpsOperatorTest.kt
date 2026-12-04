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
import com.wingify.constants.Constants.PREFS_NAME
import com.wingify.models.user.WingifyInitOptions
import com.wingify.models.user.WingifyUserContext
import com.wingify.packages.segmentation_evaluator.evaluators.SurveyEventOperandEvaluator
import com.wingify.providers.StorageProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.ref.WeakReference

/**
 * NPS category leaves with a comparison operator, e.g. `{"..._vwo_surveyQuestionSubmitted_1884":
 * "lte(promoter)"}`.
 *
 * Expected scores come from the backend's own range table in `ConfiguratorService`, which
 * rewrites `gte(category)` to `0-10 | 7-10 | 9-10` and `lte(category)` to `0-6 | 0-8 | 0-10`
 * (detractor, passive, promoter), so a comparison against a category uses that category's
 * boundary.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class SurveyEventOperandEvaluatorNpsOperatorTest {

    private lateinit var context: Context
    private lateinit var evaluator: SurveyEventOperandEvaluator

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        StorageProvider.contextRef = WeakReference(context)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        val serviceContainer = ServiceContainer(
            settingsManager = null,
            options = WingifyInitOptions(),
            settings = null,
            loggerService = null,
        )
        evaluator = SurveyEventOperandEvaluator(serviceContainer, context)
    }

    @Test
    fun ltePromoter_matchesScoresUpToTen() {
        assertEveryScore("lte(promoter)", (0..10).toList())
    }

    @Test
    fun ltePassive_matchesScoresUpToEight() {
        assertEveryScore("lte(passive)", (0..8).toList())
        assertNoScore("lte(passive)", listOf(9, 10))
    }

    @Test
    fun lteDetractor_matchesScoresUpToSix() {
        assertEveryScore("lte(detractor)", (0..6).toList())
        assertNoScore("lte(detractor)", listOf(7, 8, 9, 10))
    }

    @Test
    fun gtePromoter_matchesScoresFromNine() {
        assertEveryScore("gte(promoter)", listOf(9, 10))
        assertNoScore("gte(promoter)", (0..8).toList())
    }

    @Test
    fun gtePassive_matchesScoresFromSeven() {
        assertEveryScore("gte(passive)", (7..10).toList())
        assertNoScore("gte(passive)", (0..6).toList())
    }

    @Test
    fun gteDetractor_matchesEveryScore() {
        assertEveryScore("gte(detractor)", (0..10).toList())
    }

    @Test
    fun eqPromoter_behavesLikeTheBareCategory() {
        assertEveryScore("eq(promoter)", listOf(9, 10))
        assertNoScore("eq(promoter)", (0..8).toList())
    }

    @Test
    fun ltAndGtOnCategory_areNotInventedAndFallThrough() {
        // The backend defines no category meaning for lt/gt, so neither may match a score here.
        seedScore(10)
        assertFalse(evaluate("lt(promoter)"))

        seedScore(0)
        assertFalse(evaluate("gt(detractor)"))
    }

    @Test
    fun operator_toleratesQuotesWhitespaceAndMixedCase() {
        seedScore(10)

        assertTrue(evaluate("LTE(Promoter)"))
        assertTrue(evaluate(" lte( promoter ) "))
        assertTrue(evaluate("\"lte(promoter)\""))
    }

    @Test
    fun operator_doesNotMatchMissingSubmission() {
        assertFalse(evaluate("lte(promoter)"))
    }

    @Test
    fun operator_doesNotMatchTextOrOtherAnswers() {
        seedStored("""["New York, NY"]""")
        assertFalse(evaluate("lte(promoter)"))

        seedStored("""[{"id":0,"value":"typed text"}]""")
        assertFalse(evaluate("lte(promoter)"))
    }

    @Test
    fun operator_ignoresALiteralCategoryAnswer() {
        // A literal "promoter" answer is what the bare form matches; a comparison is about scores.
        seedStored("""["promoter"]""")

        assertFalse(evaluate("lte(promoter)"))
    }

    @Test
    fun operatorOnUnknownCategory_fallsBackToNormalComparison() {
        seedScore(9)

        // Not an NPS category, so this must keep the existing numeric operand behaviour (gt(3)).
        assertTrue(evaluate("gt(3)"))
        assertFalse(evaluate("gt(9)"))
    }

    private fun assertEveryScore(dsl: String, scores: List<Int>) {
        scores.forEach { score ->
            seedScore(score)
            assertTrue("$dsl should match score $score", evaluate(dsl))
        }
    }

    private fun assertNoScore(dsl: String, scores: List<Int>) {
        scores.forEach { score ->
            seedScore(score)
            assertFalse("$dsl should not match score $score", evaluate(dsl))
        }
    }

    private fun seedScore(score: Int) = seedStored("[\"$score\"]")

    private fun seedStored(stored: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("${USER_ID}_$SUBMITTED_KEY", stored)
            .commit()
    }

    private fun evaluate(dslValue: String): Boolean {
        val escaped = dslValue.replace("\\", "\\\\").replace("\"", "\\\"")
        val dsl = WingifyClient.objectMapper.readTree("""{"$SUBMITTED_KEY":"$escaped"}""")
        val user = WingifyUserContext().apply { id = USER_ID }
        return evaluator.evaluate(dsl, emptyMap(), user) == true
    }

    private companion object {
        const val USER_ID = "nabin1"

        /** Survey 272, NPS question 1884 — the leaf shape in the reported settings. */
        const val SUBMITTED_KEY = "272_vwo_surveyQuestionSubmitted_1884"
    }
}

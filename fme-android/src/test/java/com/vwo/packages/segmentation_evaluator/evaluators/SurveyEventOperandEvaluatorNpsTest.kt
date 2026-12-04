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
 * NPS category conditions (Promoters 9–10, Passives 7–8, Detractors 0–6).
 *
 * The v2-settings DSL sends the category id as the leaf value
 * (`{"273_vwo_surveyQuestionSubmitted_1890":"promoter"}`) while Insights stores the raw
 * score (`["9"]`), so the evaluator must map the category onto the score range itself.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class SurveyEventOperandEvaluatorNpsTest {

    private lateinit var context: Context
    private lateinit var evaluator: SurveyEventOperandEvaluator
    private lateinit var user: WingifyUserContext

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
        user = WingifyUserContext().apply { id = USER_ID }
    }

    @Test
    fun promoter_matchesScoresNineAndTen() {
        assertMatchesEveryScore("promoter", listOf(9, 10))
    }

    @Test
    fun promoter_rejectsScoresOutsideRange() {
        assertMatchesNoScore("promoter", listOf(0, 6, 7, 8, 11))
    }

    @Test
    fun passive_matchesScoresSevenAndEight() {
        assertMatchesEveryScore("passive", listOf(7, 8))
    }

    @Test
    fun passive_rejectsScoresOutsideRange() {
        assertMatchesNoScore("passive", listOf(0, 6, 9, 10))
    }

    @Test
    fun detractor_matchesScoresZeroThroughSix() {
        assertMatchesEveryScore("detractor", (0..6).toList())
    }

    @Test
    fun detractor_rejectsScoresOutsideRange() {
        assertMatchesNoScore("detractor", listOf(7, 8, 9, 10))
    }

    @Test
    fun category_matchesUnquotedNumericStoredScore() {
        seedScore(9)

        assertTrue(evaluate("promoter", key = RAW_SCORE_KEY))
    }

    @Test
    fun category_isCaseInsensitive() {
        seedScore(10)

        assertTrue(evaluate("Promoter"))
        assertTrue(evaluate("PROMOTER"))
    }

    @Test
    fun category_rejectsEmptyAnswer() {
        seedStored("""[""]""")

        assertFalse(evaluate("detractor"))
    }

    @Test
    fun category_rejectsOtherOptionObjectAnswer() {
        seedStored("""[{"id":0,"value":"typed text"}]""")

        assertFalse(evaluate("detractor"))
    }

    @Test
    fun category_rejectsTextAnswerEvenWhenScoreShaped() {
        seedStored("""["New York, NY"]""")

        assertFalse(evaluate("promoter"))
    }

    @Test
    fun category_doesNotMatchMissingSubmission() {
        assertFalse(evaluate("promoter"))
    }

    @Test
    fun category_rejectsScoreAboveNpsTopOfScale() {
        seedScore(11)

        assertFalse(evaluate("promoter"))
        assertFalse(evaluate("detractor"))
    }

    /**
     * Asserts every score in [scores] satisfies the category, one seeded submission per score.
     */
    private fun assertMatchesEveryScore(categoryDsl: String, scores: List<Int>) {
        scores.forEach { score ->
            seedScore(score)
            assertTrue("$categoryDsl should match score $score", evaluate(categoryDsl))
        }
    }

    /**
     * Asserts no score in [scores] satisfies the category, one seeded submission per score.
     */
    private fun assertMatchesNoScore(categoryDsl: String, scores: List<Int>) {
        scores.forEach { score ->
            seedScore(score)
            assertFalse("$categoryDsl should not match score $score", evaluate(categoryDsl))
        }
    }

    private fun seedScore(score: Int) {
        seedStored("[\"$score\"]")
    }

    private fun seedStored(stored: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("${USER_ID}_$SUBMITTED_KEY", stored)
            .commit()
    }

    private fun evaluate(categoryDsl: String, key: String = SUBMITTED_KEY): Boolean {
        val escaped = categoryDsl.replace("\"", "\\\"")
        val dsl = WingifyClient.objectMapper.readTree("""{"$key":"$escaped"}""")
        return evaluator.evaluate(dsl, emptyMap(), user) == true
    }

    private companion object {
        const val USER_ID = "nabin1"

        /** Survey 273, NPS question 1890 — the live campaign 45 pre-segmentation leaf. */
        const val SUBMITTED_KEY = "273_vwo_surveyQuestionSubmitted_1890"

        /** Same question, answered without Insights' JSON-array wrapping. */
        const val RAW_SCORE_KEY = "273_vwo_surveyQuestionSubmitted_1890"
    }
}

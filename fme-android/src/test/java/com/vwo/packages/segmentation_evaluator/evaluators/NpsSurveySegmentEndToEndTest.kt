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
import com.wingify.packages.segmentation_evaluator.evaluators.SegmentEvaluator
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
 * Runs the live `checkThisFlowOut` rollout segment (account 3000220, campaign 45) through
 * [SegmentEvaluator], the same path `getFlag()` takes.
 *
 * The leaf is `{"273_vwo_surveyQuestionSubmitted_1890":"promoter"}` — an NPS category condition
 * on survey 273's NPS question 1890, exactly as the v2-settings endpoint ships it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class NpsSurveySegmentEndToEndTest {

    private lateinit var context: Context
    private lateinit var evaluator: SegmentEvaluator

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
        evaluator = SegmentEvaluator(serviceContainer).apply {
            this.context = WingifyUserContext().apply { id = USER_ID }
        }
    }

    @Test
    fun livePromoterSegment_enablesFlagForNpsNineSubmission() {
        seedSubmission("9")

        assertTrue(evaluator.isSegmentationValid(read(LIVE_SEGMENT), emptyMap()))
    }

    @Test
    fun livePromoterSegment_enablesFlagForNpsTenSubmission() {
        seedSubmission("10")

        assertTrue(evaluator.isSegmentationValid(read(LIVE_SEGMENT), emptyMap()))
    }

    @Test
    fun livePromoterSegment_keepsFlagDisabledForPassiveAndDetractorScores() {
        listOf("0", "6", "7", "8").forEach { score ->
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
            seedSubmission(score)

            assertFalse(
                "score $score is not a promoter",
                evaluator.isSegmentationValid(read(LIVE_SEGMENT), emptyMap()),
            )
        }
    }

    @Test
    fun livePromoterSegment_keepsFlagDisabledWithoutSubmission() {
        assertFalse(evaluator.isSegmentationValid(read(LIVE_SEGMENT), emptyMap()))
    }

    @Test
    fun livePromoterSegment_ignoresAnotherUsersSubmission() {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("someone_else_$SUBMITTED_KEY", "[\"9\"]")
            .commit()

        assertFalse(evaluator.isSegmentationValid(read(LIVE_SEGMENT), emptyMap()))
    }

    @Test
    fun livePromoterSegment_ignoresAnotherSurveyOrQuestion() {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("${USER_ID}_273_vwo_surveyQuestionSubmitted_1891", "[\"9\"]")
            .putString("${USER_ID}_274_vwo_surveyQuestionSubmitted_1890", "[\"9\"]")
            .commit()

        assertFalse(evaluator.isSegmentationValid(read(LIVE_SEGMENT), emptyMap()))
    }

    @Test
    fun livePromoterSegment_stillHonoursNotWrapper() {
        seedSubmission("9")

        assertFalse(
            evaluator.isSegmentationValid(read("""{"not":$LIVE_SEGMENT}"""), emptyMap())
        )
    }

    @Test
    fun ltePromoterSegment_enablesFlagForAnyScore() {
        listOf("0", "6", "9", "10").forEach { score ->
            seedSubmission(score, COMPARISON_KEY)

            assertTrue(
                "lte(promoter) is score <= 10, so $score must pass",
                evaluator.isSegmentationValid(read(LTE_PROMOTER_SEGMENT), emptyMap()),
            )
        }
    }

    @Test
    fun ltePromoterSegment_keepsFlagDisabledWithoutSubmission() {
        assertFalse(evaluator.isSegmentationValid(read(LTE_PROMOTER_SEGMENT), emptyMap()))
    }

    @Test
    fun lteDetractorSegment_enablesFlagOnlyBelowSeven() {
        seedSubmission("6", COMPARISON_KEY)
        assertTrue(evaluator.isSegmentationValid(read(LTE_DETRACTOR_SEGMENT), emptyMap()))

        seedSubmission("7", COMPARISON_KEY)
        assertFalse(evaluator.isSegmentationValid(read(LTE_DETRACTOR_SEGMENT), emptyMap()))
    }

    @Test
    fun gtePromoterSegment_enablesFlagOnlyFromNine() {
        seedSubmission("9", COMPARISON_KEY)
        assertTrue(evaluator.isSegmentationValid(read(GTE_PROMOTER_SEGMENT), emptyMap()))

        seedSubmission("8", COMPARISON_KEY)
        assertFalse(evaluator.isSegmentationValid(read(GTE_PROMOTER_SEGMENT), emptyMap()))
    }

    private fun seedSubmission(score: String, questionKey: String = SUBMITTED_KEY) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("${USER_ID}_$questionKey", "[\"$score\"]")
            .commit()
    }

    private fun read(json: String) = WingifyClient.objectMapper.readTree(json)

    private companion object {
        const val USER_ID = "nabin1"
        const val SUBMITTED_KEY = "273_vwo_surveyQuestionSubmitted_1890"

        /** Survey 272, NPS question 1884 — the comparison-leaf shape from the reported settings. */
        const val COMPARISON_KEY = "272_vwo_surveyQuestionSubmitted_1884"

        /** Campaign 45, variation 1 `segments`, as returned by the live v2-settings endpoint. */
        const val LIVE_SEGMENT =
            """{"or":[{"273_vwo_surveyQuestionSubmitted_1890":"promoter"}]}"""

        /** The comparison form, as reported for survey 272 question 1884. */
        const val LTE_PROMOTER_SEGMENT =
            """{"or":[{"272_vwo_surveyQuestionSubmitted_1884":"lte(promoter)"}]}"""
        const val LTE_DETRACTOR_SEGMENT =
            """{"or":[{"272_vwo_surveyQuestionSubmitted_1884":"lte(detractor)"}]}"""
        const val GTE_PROMOTER_SEGMENT =
            """{"or":[{"272_vwo_surveyQuestionSubmitted_1884":"gte(promoter)"}]}"""
    }
}

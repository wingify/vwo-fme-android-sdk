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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.ref.WeakReference

/**
 * Every permutation of NPS category (promoter, passive, detractor) × leaf form (bare, `eq`,
 * `lte`, `gte`) across the whole 0–10 scale.
 *
 * Each expectation is an 11-character result string for scores 0..10, where `1` means the leaf
 * matched. Writing the vector out in full makes a wrong boundary visible as a wrong character
 * rather than a silently passing loop.
 *
 * Expected values come from the backend's `ConfiguratorService` table: a category is the bucket
 * promoter 9–10 / passive 7–8 / detractor 0–6, `gte(category)` compares against the bucket's
 * lower bound and `lte(category)` against its upper bound.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class NpsCategoryPermutationTest {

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
    fun promoter_bare_matchesOnlyNineAndTen() {
        assertEquals("00000000011", acrossScale("promoter"))
    }

    @Test
    fun promoter_eq_matchesBareForm() {
        assertEquals("00000000011", acrossScale("eq(promoter)"))
    }

    @Test
    fun promoter_lte_matchesEverythingUpToTen() {
        assertEquals("11111111111", acrossScale("lte(promoter)"))
    }

    @Test
    fun promoter_gte_matchesFromNine() {
        assertEquals("00000000011", acrossScale("gte(promoter)"))
    }

    @Test
    fun passive_bare_matchesOnlySevenAndEight() {
        assertEquals("00000001100", acrossScale("passive"))
    }

    @Test
    fun passive_eq_matchesBareForm() {
        assertEquals("00000001100", acrossScale("eq(passive)"))
    }

    @Test
    fun passive_lte_matchesUpToEight() {
        assertEquals("11111111100", acrossScale("lte(passive)"))
    }

    @Test
    fun passive_gte_matchesFromSeven() {
        assertEquals("00000001111", acrossScale("gte(passive)"))
    }

    @Test
    fun detractor_bare_matchesZeroThroughSix() {
        assertEquals("11111110000", acrossScale("detractor"))
    }

    @Test
    fun detractor_eq_matchesBareForm() {
        assertEquals("11111110000", acrossScale("eq(detractor)"))
    }

    @Test
    fun detractor_lte_matchesUpToSix() {
        assertEquals("11111110000", acrossScale("lte(detractor)"))
    }

    @Test
    fun detractor_gte_matchesTheWholeScale() {
        assertEquals("11111111111", acrossScale("gte(detractor)"))
    }

    @Test
    fun bareAndEqAreIdenticalForEveryCategory() {
        // Both sides are pinned to an explicit vector, so this cannot pass by both being wrong
        // in the same way: eq(category) must reproduce the category's bucket exactly.
        val expectedByCategory = mapOf(
            "detractor" to "11111110000",
            "passive" to "00000001100",
            "promoter" to "00000000011",
        )

        expectedByCategory.forEach { (category, expected) ->
            assertEquals("bare $category", expected, acrossScale(category))
            assertEquals("eq($category)", expected, acrossScale("eq($category)"))
        }
    }

    @Test
    fun theThreeCategoriesPartitionTheScale() {
        // Every score belongs to exactly one bucket: the bare forms must tile 0..10 with no gap
        // and no overlap. This is what makes promoter/passive/detractor a valid partition.
        val perScore = (0..10).map { score ->
            NPS_CATEGORIES.count { category -> matches(category, score) }
        }

        assertEquals(List(11) { 1 }, perScore)
    }

    @Test
    fun ltAndGtOnACategoryNeverMatch() {
        // No backend meaning exists for these on a category, so they must not match any score.
        NPS_CATEGORIES.forEach { category ->
            assertEquals("lt($category)", "00000000000", acrossScale("lt($category)"))
            assertEquals("gt($category)", "00000000000", acrossScale("gt($category)"))
        }
    }

    @Test
    fun caseAndWhitespaceDoNotChangeAnyResult() {
        // Each form is pinned to its expected vector as well as compared to its variant, so a
        // parser that rejected the variant would fail here rather than agree with itself.
        NPS_CATEGORIES.forEach { category ->
            val lowerBound = BOUNDARIES.getValue(category).first
            val upperBound = BOUNDARIES.getValue(category).second
            val bucket = BUCKETS.getValue(category)

            assertEquals(bucket, acrossScale(category))
            assertEquals(bucket, acrossScale(category.uppercase()))
            assertEquals(bucket, acrossScale("  $category  "))

            assertEquals(upperBound, acrossScale("lte($category)"))
            assertEquals(upperBound, acrossScale("LTE(${category.uppercase()})"))
            assertEquals(upperBound, acrossScale(" lte( $category ) "))

            assertEquals(lowerBound, acrossScale("gte($category)"))
            assertEquals(lowerBound, acrossScale("GTE(${category.uppercase()})"))
            assertEquals(lowerBound, acrossScale(" gte( $category ) "))
        }
    }

    @Test
    fun noCategoryFormMatchesMissingSubmission() {
        NPS_CATEGORIES.forEach { category ->
            listOf(category, "eq($category)", "lte($category)", "gte($category)").forEach { dsl ->
                assertFalse("$dsl must not match an absent submission", evaluate(dsl))
            }
        }
    }

    @Test
    fun noCategoryFormMatchesTextOrOtherAnswers() {
        NPS_CATEGORIES.forEach { category ->
            listOf(category, "eq($category)", "lte($category)", "gte($category)").forEach { dsl ->
                seedStored("""["New York, NY"]""")
                assertFalse("$dsl must not match a text answer", evaluate(dsl))

                seedStored("""[{"id":0,"value":"typed text"}]""")
                assertFalse("$dsl must not match an Other answer", evaluate(dsl))
            }
        }
    }

    /** `1`/`0` per score 0..10 stating whether [dsl] matched. */
    private fun acrossScale(dsl: String): String = (0..10).joinToString("") { score ->
        if (matches(dsl, score)) "1" else "0"
    }

    private fun matches(dsl: String, score: Int): Boolean {
        seedStored("[\"$score\"]")
        return evaluate(dsl)
    }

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
        const val SUBMITTED_KEY = "272_vwo_surveyQuestionSubmitted_1884"
        val NPS_CATEGORIES = listOf("detractor", "passive", "promoter")

        /** Score vector 0..10 for each category's bucket. */
        val BUCKETS = mapOf(
            "detractor" to "11111110000",
            "passive" to "00000001100",
            "promoter" to "00000000011",
        )

        /** `gte(category)` then `lte(category)` vectors, from the category's own bounds. */
        val BOUNDARIES = mapOf(
            "detractor" to ("11111111111" to "11111110000"),
            "passive" to ("00000001111" to "11111111100"),
            "promoter" to ("00000000011" to "11111111111"),
        )
    }
}

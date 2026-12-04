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

import com.wingify.packages.segmentation_evaluator.evaluators.SurveyDslKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SurveyDslKeyEvaluatorTest {

    @Test
    fun parse_specificSurveyQuestionSubmitted() {
        val parsed = SurveyDslKey.parse("255_vwo_surveyQuestionSubmitted_111")!!
        assertEquals("255", parsed.surveyId)
        assertEquals("QuestionSubmitted", parsed.eventName)
        assertEquals("111", parsed.questionId)
        assertEquals(
            "survey 255, question 111, event QuestionSubmitted",
            parsed.describe(),
        )
    }

    @Test
    fun parse_specificSurveyQuestionAttempted() {
        val parsed = SurveyDslKey.parse("255_vwo_surveyQuestionAttempted_20")!!
        assertEquals("255", parsed.surveyId)
        assertEquals("QuestionAttempted", parsed.eventName)
        assertEquals("20", parsed.questionId)
        assertEquals(
            "survey 255, question 20, event QuestionAttempted",
            parsed.describe(),
        )
    }

    @Test
    fun parse_anyQuestionInSurvey() {
        val parsed = SurveyDslKey.parse("252_vwo_surveyQuestionDisplayed")!!
        assertEquals("252", parsed.surveyId)
        assertEquals("QuestionDisplayed", parsed.eventName)
        assertNull(parsed.questionId)
        assertEquals(
            "survey 252, question any, event QuestionDisplayed",
            parsed.describe(),
        )
    }

    @Test
    fun parse_anySurveyDisplayed() {
        val parsed = SurveyDslKey.parse("vwo_surveyDisplayed")!!
        assertNull(parsed.surveyId)
        assertEquals("Displayed", parsed.eventName)
        assertNull(parsed.questionId)
        assertEquals("survey any, question n/a, event Displayed", parsed.describe())
    }

    @Test
    fun parse_rejectsUnknownEvent() {
        assertNull(SurveyDslKey.parse("255_vwo_surveyUnknown_1"))
        assertNull(SurveyDslKey.parse("price"))
    }

    @Test
    fun matches_anyQuestionMatchesPerQuestionStoredKey() {
        // Dashboard Any-question omits question id; Insights only stores …_1808 / …_1807.
        val dsl = SurveyDslKey.parse("255_vwo_surveyQuestionSubmitted")!!
        val stored1808 = SurveyDslKey.parse("255_vwo_surveyQuestionSubmitted_1808")!!
        val stored1807 = SurveyDslKey.parse("255_vwo_surveyQuestionSubmitted_1807")!!
        val otherSurvey = SurveyDslKey.parse("256_vwo_surveyQuestionSubmitted_1808")!!
        val otherEvent = SurveyDslKey.parse("255_vwo_surveyQuestionDisplayed_1808")!!

        assertTrue(dsl.isAggregate)
        assertTrue(dsl.matches(stored1808))
        assertTrue(dsl.matches(stored1807))
        assertFalse(dsl.matches(otherSurvey))
        assertFalse(dsl.matches(otherEvent))
    }

    @Test
    fun matches_anySurveyMatchesPerSurveyStoredKey() {
        // Dashboard Any-survey omits survey id; Insights writes `{surveyId}_vwo_surveyDisplayed`.
        val dsl = SurveyDslKey.parse("vwo_surveyDisplayed")!!
        assertTrue(dsl.isAggregate)
        assertTrue(dsl.matches(SurveyDslKey.parse("255_vwo_surveyDisplayed")!!))
        assertFalse(dsl.matches(SurveyDslKey.parse("255_vwo_surveyCompleted")!!))
    }

    @Test
    fun isDisplayedOrAttempted_coversSurveyAndQuestionPresenceEvents() {
        assertTrue(SurveyDslKey.parse("255_vwo_surveyDisplayed")!!.isDisplayedOrAttempted)
        assertTrue(SurveyDslKey.parse("255_vwo_surveyAttempted")!!.isDisplayedOrAttempted)
        assertTrue(SurveyDslKey.parse("255_vwo_surveyQuestionDisplayed_1")!!.isDisplayedOrAttempted)
        assertTrue(SurveyDslKey.parse("255_vwo_surveyQuestionAttempted_1")!!.isDisplayedOrAttempted)
        assertFalse(SurveyDslKey.parse("255_vwo_surveyQuestionSubmitted_1")!!.isDisplayedOrAttempted)
        assertFalse(SurveyDslKey.parse("255_vwo_surveyCompleted")!!.isDisplayedOrAttempted)
    }

    @Test
    fun matches_specificQuestionDoesNotWildcardOtherQuestions() {
        // A specific question id must not match a different question on the same survey.
        val dsl = SurveyDslKey.parse("255_vwo_surveyQuestionSubmitted_1808")!!
        assertFalse(dsl.isAggregate)
        assertTrue(dsl.matches(SurveyDslKey.parse("255_vwo_surveyQuestionSubmitted_1808")!!))
        assertFalse(dsl.matches(SurveyDslKey.parse("255_vwo_surveyQuestionSubmitted_1807")!!))
    }
}

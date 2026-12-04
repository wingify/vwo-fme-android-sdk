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

import com.wingify.WingifyClient
import com.wingify.packages.segmentation_evaluator.evaluators.SurveySegmentDslAdapter
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class SurveySegmentDslAdapterTest {

    @Test
    fun normalizeToSurveyOperand_returnsSameNodeForBareSurveyLeaves() {
        val anySurvey = read("""{"vwo_surveyDisplayed":true}""")
        val specific = read("""{"252_vwo_surveyClosed":true}""")
        val anyQuestion = read("""{"252_vwo_surveyQuestionDisplayed":true}""")
        val submitted = read("""{"252_vwo_surveyQuestionSubmitted_1783":"wildcard(*x*)"}""")

        assertSame(anySurvey, SurveySegmentDslAdapter.normalizeToSurveyOperand(anySurvey))
        assertSame(specific, SurveySegmentDslAdapter.normalizeToSurveyOperand(specific))
        assertSame(anyQuestion, SurveySegmentDslAdapter.normalizeToSurveyOperand(anyQuestion))
        assertSame(submitted, SurveySegmentDslAdapter.normalizeToSurveyOperand(submitted))
    }

    @Test
    fun normalizeToSurveyOperand_returnsNullForOperatorsAndCustomVariables() {
        assertNull(SurveySegmentDslAdapter.normalizeToSurveyOperand(read("""{"and":[]}""")))
        assertNull(SurveySegmentDslAdapter.normalizeToSurveyOperand(read("""{"or":[]}""")))
        assertNull(SurveySegmentDslAdapter.normalizeToSurveyOperand(read("""{"not":{}}""")))
        assertNull(
            SurveySegmentDslAdapter.normalizeToSurveyOperand(
                read("""{"custom_variable":{"price":"100"}}"""),
            ),
        )
        assertNull(
            SurveySegmentDslAdapter.normalizeToSurveyOperand(
                read("""{"custom_variable":{"252_vwo_surveyDisplayed":true}}"""),
            ),
        )
        assertNull(SurveySegmentDslAdapter.normalizeToSurveyOperand(read("""{"price":"100"}""")))
    }

    @Test
    fun normalizeToSurveyOperand_returnsNullForEmptyMultiFieldOrNonObject() {
        assertNull(SurveySegmentDslAdapter.normalizeToSurveyOperand(read("""{}""")))
        assertNull(
            SurveySegmentDslAdapter.normalizeToSurveyOperand(
                read("""{"vwo_surveyDisplayed":true,"vwo_surveyCompleted":true}"""),
            ),
        )
        assertNull(SurveySegmentDslAdapter.normalizeToSurveyOperand(read("""true""")))
        assertNull(SurveySegmentDslAdapter.normalizeToSurveyOperand(read("""[]""")))
    }

    @Test
    fun normalizeToSurveyOperand_returnsNonNullForAllAllowlistedEventShapes() {
        listOf(
            """{"vwo_surveyAttempted":true}""",
            """{"vwo_surveyCompleted":true}""",
            """{"vwo_surveyClosed":true}""",
            """{"vwo_surveyReachedThankyou":true}""",
            """{"vwo_surveyQuestionDisplayed":true}""",
            """{"vwo_surveyQuestionAttempted":true}""",
            """{"vwo_surveyQuestionSubmitted":true}""",
            """{"99_vwo_surveyQuestionDisplayed_1":0}""",
        ).forEach { json ->
            assertNotNull(json, SurveySegmentDslAdapter.normalizeToSurveyOperand(read(json)))
        }
    }

    private fun read(json: String) = WingifyClient.objectMapper.readTree(json)
}

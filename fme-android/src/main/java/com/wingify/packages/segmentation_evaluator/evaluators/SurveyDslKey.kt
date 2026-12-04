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
package com.wingify.packages.segmentation_evaluator.evaluators

import com.wingify.constants.Constants.REGEX_SURVEY_DSL_KEY

/**
 * Parsed Pulse / Insights survey DSL leaf key.
 *
 * Dashboard "Any survey" / "Any question" omit the id; Insights never writes that
 * aggregate key — it writes per-id keys (`255_vwo_surveyQuestionSubmitted_1808`).
 * [matches] maps the omitted id onto those stored keys.
 *
 * Shapes: `{surveyId}_vwo_survey{Event}_{questionId}` with optional surveyId and questionId.
 */
internal data class SurveyDslKey(
    val surveyId: String?,
    val eventName: String,
    val questionId: String?,
    val raw: String,
) {
    /**
     * Human-readable leaf label, e.g.
     * `survey 255, question 111, event QuestionSubmitted`.
     *
     * @return Label with the survey id or `any`, the question id, `any`, or `n/a`, and the event name.
     */
    fun describe(): String {
        val survey = surveyId ?: "any"
        val question = when {
            questionId != null -> questionId
            // Question* with no id is dashboard "Any question"; survey events have no question.
            eventName.startsWith("Question") -> "any"
            else -> "n/a"
        }
        return "survey $survey, question $question, event $eventName"
    }

    /**
     * True when this DSL leaf must scan per-id Insights keys.
     *
     * `vwo_surveyDisplayed` (no survey id) = any survey.
     * `255_vwo_surveyQuestionSubmitted` (Question* event, no question id) = any question.
     * `255_vwo_surveyDisplayed` is a specific survey, not aggregate — it has no question id
     * because survey-level events never have one.
     *
     * @return `true` when the survey id is omitted, or a question event omits the question id.
     */
    val isAggregate: Boolean
        get() = surveyId == null || (eventName.startsWith("Question") && questionId == null)

    /**
     * Insights stores `"true"` for these; Submitted stores the answer.
     *
     * @return `true` for Displayed, Attempted, QuestionDisplayed, and QuestionAttempted.
     */
    val isDisplayedOrAttempted: Boolean
        get() = eventName == "Displayed" || eventName == "Attempted" ||
            eventName == "QuestionDisplayed" || eventName == "QuestionAttempted"

    /**
     * Whether a stored Insights key satisfies this DSL leaf.
     *
     * Omitted survey/question id is a wildcard (Any). A present id must match exactly so
     * another survey or a specific other question cannot leak into this leaf.
     *
     * @param stored Key parsed from an Insights prefs entry.
     * @return `true` when the event matches and every id present on this leaf equals [stored].
     */
    fun matches(stored: SurveyDslKey): Boolean {
        if (eventName != stored.eventName) return false
        if (surveyId != null && surveyId != stored.surveyId) return false
        if (questionId != null && questionId != stored.questionId) return false
        return true
    }

    companion object {
        private val PATTERN = Regex(REGEX_SURVEY_DSL_KEY)

        /**
         * Parses a Pulse survey event key.
         *
         * @param dslKey Segment leaf key, with or without survey and question ids.
         * @return Parsed key, or `null` when [dslKey] is not a Pulse survey event.
         */
        fun parse(dslKey: String): SurveyDslKey? {
            val match = PATTERN.matchEntire(dslKey) ?: return null
            return SurveyDslKey(
                surveyId = match.groupValues[1].ifEmpty { null },
                eventName = match.groupValues[2],
                questionId = match.groupValues[3].ifEmpty { null },
                raw = dslKey,
            )
        }
    }
}

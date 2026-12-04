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

/**
 * NPS response category from a Pulse pre-segmentation condition.
 *
 * A v2-settings leaf names the dashboard category instead of the answer
 * (`{"272_vwo_surveyQuestionSubmitted_1884":"promoter"}`), while Insights stores the raw 0–10
 * score on device (`["9"]`). Nothing on the device compared the two, so the category's score
 * range is applied here. Buckets are the dashboard's own: promoter 9–10, passive 7–8,
 * detractor 0–6.
 */
internal enum class NpsResponseCategory(private val scoreRange: IntRange) {
    PROMOTER(9..10),
    PASSIVE(7..8),
    DETRACTOR(0..6);

    /**
     * A comparison operator applied to a category compares against the category's boundary, not
     * its whole bucket. The boundaries are the backend's own `ConfiguratorService` table, which
     * rewrites the pair into a score range before the condition ships
     * (`gte` -> `0-10 | 7-10 | 9-10`, `lte` -> `0-6 | 0-8 | 0-10`).
     *
     * @param score Answer to the NPS question.
     * @return `true` when [score] is on the correct side of this category's boundary.
     */
    fun isWithinScoreOf(operator: NpsScoreOperator, score: Int): Boolean =
        when (operator) {
            NpsScoreOperator.LTE -> score <= scoreRange.last
            NpsScoreOperator.GTE -> score >= scoreRange.first
            NpsScoreOperator.EQ -> containsScore(score)
        }

    /**
     * @param score Answer to the NPS question.
     * @return `true` when [score] falls in this category's bucket.
     */
    fun containsScore(score: Int): Boolean = score in scoreRange

    companion object {
        /**
         * Resolves a DSL leaf value to its category.
         *
         * @param dslValue Operand value from the segment leaf; surrounding quotes and whitespace
         *        are ignored, matching is case-insensitive.
         * @return The category, or `null` when [dslValue] is not an NPS category id.
         */
        fun fromDslValue(dslValue: String): NpsResponseCategory? = values().firstOrNull {
            it.name.equals(dslValue.trim().trim('"'), ignoreCase = true)
        }
    }
}

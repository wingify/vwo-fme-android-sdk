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
 * Comparison operator wrapped around an NPS category in a survey segment leaf, e.g.
 * `{"272_vwo_surveyQuestionSubmitted_1884":"lte(promoter)"}`.
 *
 * Only `lte` and `gte` are recognised, because those are the only two the backend rewrites
 * against a category range (`ConfiguratorService` maps `gte` to `0-10 | 7-10 | 9-10` and `lte` to
 * `0-6 | 0-8 | 0-10`). `lt`/`gt` are deliberately absent: the backend has no defined meaning for
 * them on a category, so they must fall through to the ordinary operand path rather than get a
 * behaviour invented here.
 */
internal enum class NpsScoreOperator(private val prefix: String) {
    LTE("lte"),
    GTE("gte"),
    EQ("eq");

    companion object {
        /** `{prefix}({category})`, e.g. `lte(promoter)`; surrounding whitespace is tolerated. */
        private val PATTERN = Regex("""^(lte|gte|eq)\s*\(\s*(.+?)\s*\)$""", RegexOption.IGNORE_CASE)

        /**
         * Splits a leaf value into its operator and category.
         *
         * @param dslValue Operand value from the segment leaf.
         * @return The operator and category id, or `null` when [dslValue] is not an operator
         *         wrapped around an NPS category.
         */
        fun parse(dslValue: String): Pair<NpsScoreOperator, NpsResponseCategory>? {
            val match = PATTERN.matchEntire(dslValue.trim().trim('"')) ?: return null
            val operator = values().firstOrNull { it.prefix.equals(match.groupValues[1], true) }
                ?: return null
            val category = NpsResponseCategory.fromDslValue(match.groupValues[2]) ?: return null
            return operator to category
        }
    }
}

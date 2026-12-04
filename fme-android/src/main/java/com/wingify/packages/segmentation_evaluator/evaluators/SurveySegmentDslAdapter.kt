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

import com.wingify.utils.JsonNode
import com.wingify.utils.fieldNames
import com.wingify.utils.isObject

/**
 * Recognizes bare survey segment leaves and normalizes them for
 * [SurveyEventOperandEvaluator].
 *
 * Bare leaf examples (no `custom_variable` wrapper):
 * - `{ "vwo_surveyDisplayed": true }` — any survey
 * - `{ "252_vwo_surveyDisplayed": true }` — specific survey
 * - `{ "252_vwo_surveyQuestionDisplayed": true }` — any question in survey
 * - `{ "252_vwo_surveyQuestionSubmitted_1783": "wildcard(*…*)" }` — specific answer
 *
 * Returns the operand `{key:value}` unchanged when the key is a survey event key;
 * otherwise `null` so the caller can continue with normal segment operators.
 */
internal object SurveySegmentDslAdapter {

    /**
     * Accepts a single-field bare survey leaf and leaves it unchanged for evaluation.
     *
     * @param dsl Segment node that may be a bare survey leaf.
     * @return [dsl] when it is a single-field bare survey leaf; `null` otherwise.
     */
    fun normalizeToSurveyOperand(dsl: JsonNode): JsonNode? {
        if (!dsl.isObject) return null
        val names = dsl.fieldNames()
        if (!names.hasNext()) return null
        val key = names.next()
        // Bare survey leaves are always a single key/value pair.
        if (names.hasNext()) return null
        if (!SurveyEventOperandEvaluator.isSurveyEventKey(key)) return null
        return dsl
    }
}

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

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.google.gson.JsonSyntaxException
import com.wingify.ServiceContainer
import com.wingify.constants.Constants.PREFS_NAME
import com.wingify.models.user.WingifyUserContext
import com.wingify.packages.segmentation_evaluator.utils.SegmentUtil
import com.wingify.providers.StorageProvider
import com.wingify.utils.JsonNode
import com.wingify.utils.asText

/**
 * Evaluates pre-segmentation DSL operands that reference locally stored survey events.
 *
 * Supported DSL key shapes (prefs key = `{userId}_{dslKey}`):
 * - Specific survey: `252_vwo_surveyDisplayed`
 * - Any survey: `vwo_surveyDisplayed` (also matches `{surveyId}_vwo_surveyDisplayed`)
 * - Specific question: `252_vwo_surveyQuestionDisplayed_1790`
 * - Any question in survey: `252_vwo_surveyQuestionDisplayed`
 *   (also matches `{surveyId}_vwo_surveyQuestionDisplayed_{questionId}`)
 *
 * Leaves may appear bare or under `custom_variable`. Expected values may be boolean,
 * number, or string (including `wildcard(*…*)` and NPS category ids `promoter`, `passive`,
 * `detractor`, bare or wrapped in `lte`/`gte`/`eq`, which compare the stored 0–10 score against
 * the category's boundary).
 *
 * Stored by Insights in `vwo_survey_tracking` SharedPreferences.
 * Insights writes per-id keys only (`{userId}_{surveyId}_vwo_surveyQuestionSubmitted_{questionId}`).
 * Displayed/Attempted: server sends JSON boolean `true`|`false`. Insights stores `"true"`
 * when the event happened, otherwise the key is absent. `true` matches presence,
 * `false` matches absence. Submitted stores the answer (often a JSON array).
 */
internal class SurveyEventOperandEvaluator(
    private val serviceContainer: ServiceContainer,
    private val contextOverride: Context? = null,
) {

    // One snapshot per evaluator. SegmentEvaluator is created once per getFlag
    // (setContextualData), so AND/OR trees and later rules reuse this instead of
    // re-reading vwo_survey_tracking for every survey leaf.
    private val cachedPrefs: SharedPreferences? by lazy { surveyPrefs() }
    private val cachedAllPrefs: Map<String, *> by lazy {
        cachedPrefs?.all ?: emptyMap<String, Any>()
    }

    /**
     * Evaluates a survey-event operand when applicable.
     *
     * @param subDsl Operand node, either a bare survey leaf or a `custom_variable` value.
     * @param properties Segment properties. `_vwoUserId` is used when [context] has no id.
     * @param context User context. Insights keys use [WingifyUserContext.id], not the hashed id.
     * @return `true` or `false` when [subDsl] is a survey event key; `null` when it should be
     *         handled as a regular custom variable.
     */
    fun evaluate(
        subDsl: JsonNode,
        properties: Map<String, Any>,
        context: WingifyUserContext?,
    ): Boolean? {
        val entry = SegmentUtil.getKeyValue(subDsl)
        val parsedKey = SurveyDslKey.parse(entry.key) ?: return null

        // Insights keys use the VWO user id (context.id), not the hashed _vwoUserId.
        val userId = context?.id?.takeIf { it.isNotBlank() }
            ?: properties["_vwoUserId"]?.toString()?.takeIf { it.isNotBlank() }
            ?: return false

        if (parsedKey.isDisplayedOrAttempted) {
            val expected = jsonBooleanOrNull(entry.value) ?: return false
            return expected == findStoredValues(userId, parsedKey).isNotEmpty()
        }

        val expectedValue = Companion.expectedValueAsString(entry.value)
        val storedValues = findStoredValues(userId, parsedKey)
        if (storedValues.isEmpty()) {
            // No Insights key = event did not happen. Negative rules use outer `not`.
            return false
        }

        // NPS category conditions name a category, not an answer: the leaf holds the dashboard
        // category id (`promoter`) or a bound on it (`lte(promoter)`), while prefs hold the raw
        // 0-10 score. Resolve the category first so range and comparison leaves both apply.
        NpsScoreOperator.parse(expectedValue)?.let { (operator, category) ->
            return storedValues.any { npsScoreMatches(it, category, operator) }
        }
        NpsResponseCategory.fromDslValue(expectedValue)?.let { category ->
            return storedValues.any { npsScoreMatches(it, category, NpsScoreOperator.EQ) }
        }

        // Stored Submitted value is the answer (e.g. ["test"]), never "true", so a boolean DSL
        // value cannot match by text. Two distinct meanings:
        // - Any-question leaf (no question id): `true` = that question was answered at all.
        // - Specific question: the backend keeps a plain option id and collapses only an
        //   "Other" answer to `true`, so `true` = answered with an Other option.
        if (parsedKey.eventName == "QuestionSubmitted" && isBooleanTrue(entry.value)) {
            return parsedKey.isAggregate || storedValues.any(::hasOtherOptionElement)
        }
        return storedValues.firstOrNull { valuesMatch(expectedValue, it) } != null
    }

    /**
     * True when one stored answer array holds an "Other" object element.
     *
     * Insights writes an "Other" answer as `{"id":0,"value":"typed text"}`; plain options stay
     * plain ids. Only that object shape counts, so a boolean leaf cannot be satisfied by a plain
     * option or by a question that was never answered.
     *
     * @param stored Insights prefs value for the Submitted key.
     * @return `true` when the array contains an Other element.
     */
    private fun hasOtherOptionElement(stored: String): Boolean {
        val parsed = try {
            JsonParser.parseString(stored)
        } catch (e: JsonSyntaxException) {
            return false
        }
        if (!parsed.isJsonArray) return false
        return parsed.asJsonArray.any { it.isJsonObject && it.asJsonObject.has("value") }
    }

    /**
     * Insights does not write aggregate keys. Exact `{userId}_{dslKey}` first; if the DSL is
     * Any survey / Any question, scan this user's prefs for per-id keys [SurveyDslKey.matches]
     * (e.g. `255_vwo_surveyQuestionSubmitted_1808`). Specific leaves skip the scan so other
     * questions/surveys cannot match.
     *
     * Prefs are snapshotted on first use and reused for later leaves in this evaluator.
     *
     * @param userId VWO user id used as the prefs key prefix.
     * @param dslKey Parsed survey leaf to match.
     * @return Stored string values that satisfy [dslKey], or empty when none are present.
     */
    private fun findStoredValues(userId: String, dslKey: SurveyDslKey): List<String> {
        val prefs = cachedPrefs ?: return emptyList()
        val exact = prefs.getString("${userId}_${dslKey.raw}", null)
        if (exact != null) return listOf(exact)
        if (!dslKey.isAggregate) return emptyList()
        val prefix = "${userId}_"
        return cachedAllPrefs.mapNotNull { (key, value) ->
            if (!key.startsWith(prefix)) return@mapNotNull null
            val stored = SurveyDslKey.parse(key.removePrefix(prefix)) ?: return@mapNotNull null
            if (!dslKey.matches(stored)) return@mapNotNull null
            (value as? String)?.takeIf { it.isNotEmpty() }
        }
    }

    /**
     * True when [stored] satisfies [expected].
     *
     * JSON-array answers skip the scalar operand path so `lt(2)` is not applied to the
     * whole prefs string `["2"]`. Otherwise: segment operands, equality, then per-element
     * match (e.g. `gt(3)` on opinion-scale `["4"]`).
     *
     * @param expected DSL value normalized to a string.
     * @param stored Insights prefs value for this event.
     * @return `true` when any of the three comparisons succeed.
     */
    private fun valuesMatch(expected: String, stored: String): Boolean {
        val operandEvaluator = SegmentOperandEvaluator(serviceContainer)
        if (!isJsonArrayAnswer(stored)) {
            if (operandEvaluator.evaluateStringOperandDSL(expected, stored)) {
                return true
            }
        }
        if (stored.equals(expected, ignoreCase = true)) {
            return true
        }
        return matchesJsonArrayString(expected, stored, operandEvaluator)
    }

    private fun isJsonArrayAnswer(stored: String): Boolean {
        if (!stored.trim().startsWith("[")) return false
        return try {
            JsonParser.parseString(stored).isJsonArray
        } catch (e: JsonSyntaxException) {
            false
        }
    }

    /**
     * Reads a JSON boolean from [node].
     *
     * @param node Operand value from the DSL leaf.
     * @return `true` or `false` when [node] is a JSON boolean; `null` otherwise.
     */
    private fun jsonBooleanOrNull(node: JsonNode): Boolean? {
        if (!node.isJsonPrimitive) return null
        val primitive = node.asJsonPrimitive
        return if (primitive.isBoolean) primitive.asBoolean else null
    }

    /**
     * True when [node] is JSON boolean `true`.
     *
     * Numbers and strings are not presence: option id `1` must not match a Displayed/Attempted
     * or "any question submitted" check.
     *
     * @param node Operand value from the DSL leaf.
     * @return `true` only for JSON boolean `true`.
     */
    private fun isBooleanTrue(node: JsonNode): Boolean = jsonBooleanOrNull(node) == true

    /**
     * True when one stored answer satisfies an NPS category condition.
     *
     * The score is read from the answer (Insights stores `["9"]`) or from a plain scalar. An
     * "Other" answer is an object holding typed text, not a score, so it never matches. A literal
     * answer equal to the category id still matches, as it did before categories were interpreted.
     *
     * @param stored Insights prefs value for the Submitted key.
     * @param category Category from the DSL leaf value.
     * @param operator Comparison the leaf applies to [category].
     * @return `true` when the stored answer satisfies the condition.
     */
    private fun npsScoreMatches(
        stored: String,
        category: NpsResponseCategory,
        operator: NpsScoreOperator,
    ): Boolean {
        val answers = primitiveAnswerTexts(stored) ?: listOf(stored.trim().trim('"'))
        return answers.any { answer ->
            val score = answer.toIntOrNull()
            if (score != null) {
                category.isWithinScoreOf(operator, score)
            } else {
                operator == NpsScoreOperator.EQ &&
                    answer.equals(category.name, ignoreCase = true)
            }
        }
    }

    /**
     * Trimmed text of each primitive element in a JSON-array answer.
     *
     * @param stored Insights prefs value.
     * @return Element texts, or `null` when [stored] is not a JSON array so the caller can treat
     *         it as a scalar answer.
     */
    private fun primitiveAnswerTexts(stored: String): List<String>? {
        if (!isJsonArrayAnswer(stored)) return null
        val parsed = JsonParser.parseString(stored)
        if (!parsed.isJsonArray) return null
        return parsed.asJsonArray.filter { it.isJsonPrimitive }.map { it.asString.trim() }
    }

    /**
     * True when [stored] is a JSON array that contains [expected] as an element.
     *
     * Insights stores answers as JSON arrays (`["1"]`, `["New York, NY"]`). The DSL may send
     * the element as a string or number. Parsing keeps commas inside an element; a raw split
     * would treat `"New York, NY"` as two values.
     *
     * An "Other" option is stored as an object, e.g. `["2",{"id":0,"value":"typed text"}]`,
     * so those elements compare by their `value` (the typed answer). Its `id` is always `0`
     * and is not matched, so option id `0` cannot select the Other answer.
     *
     * @param expected Element to find. Surrounding quotes and whitespace are ignored.
     * @param stored Insights prefs value, expected to be a JSON array string.
     * @return `true` when any element matches [expected] ignoring case; `false` when
     *         [stored] is not a JSON array or no element matches.
     */
    private fun matchesJsonArrayString(
        expected: String,
        stored: String,
        operandEvaluator: SegmentOperandEvaluator,
    ): Boolean {
        val normalizedExpected = expected.trim().trim('"')
        val parsed = try {
            JsonParser.parseString(stored)
        } catch (e: JsonSyntaxException) {
            return false
        }
        if (!parsed.isJsonArray) return false
        return parsed.asJsonArray.any { element ->
            candidatesOf(element).any { candidate ->
                operandEvaluator.evaluateStringOperandDSL(expected, candidate) ||
                    candidate.equals(normalizedExpected, ignoreCase = true)
            }
        }
    }

    /**
     * Comparable strings for one stored answer element.
     *
     * @param element Primitive answer, or `{id, value}` object for an "Other" answer.
     * @return Primitive text, or the object's `value`; empty for other JSON shapes.
     */
    private fun candidatesOf(element: JsonElement): List<String> {
        if (element.isJsonPrimitive) return listOf(element.asString.trim())
        if (!element.isJsonObject) return emptyList()
        val value = element.asJsonObject.get("value") ?: return emptyList()
        return if (value.isJsonPrimitive) listOf(value.asString.trim()) else emptyList()
    }

    /**
     * Insights survey prefs (`vwo_survey_tracking`).
     *
     * Uses [contextOverride] in tests; otherwise the app context from [StorageProvider].
     *
     * @return null when no Android context is available.
     */
    private fun surveyPrefs(): SharedPreferences? {
        val androidContext = contextOverride ?: StorageProvider.contextRef.get()
        return androidContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    companion object {
        /**
         * True when [dslKey] is a Pulse survey event key.
         *
         * False for regular custom variables, so callers can fall through to normal segment
         * evaluation.
         *
         * @param dslKey Segment leaf key, with or without survey and question ids.
         * @return `true` when [dslKey] matches a Pulse survey event; `false` otherwise.
         */
        fun isSurveyEventKey(dslKey: String): Boolean = SurveyDslKey.parse(dslKey) != null

        /**
         * Pull DSL may send booleans/numbers (not only strings). Gson [JsonPrimitive.asString]
         * throws for non-string primitives, so normalize safely for prefs comparison.
         *
         * @param node Operand value from the DSL leaf.
         * @return String form of a primitive, or the node's text when [node] is not primitive.
         */
        internal fun expectedValueAsString(node: JsonNode): String {
            if (!node.isJsonPrimitive) {
                return node.asText()
            }
            val primitive: JsonPrimitive = node.asJsonPrimitive
            return when {
                primitive.isString -> primitive.asString
                primitive.isBoolean -> primitive.asBoolean.toString()
                primitive.isNumber -> primitive.asNumber.toString()
                else -> primitive.toString()
            }
        }
    }
}

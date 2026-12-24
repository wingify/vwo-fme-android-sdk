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

package com.wingify.utils

import com.vwo.packages.logger.enums.LogLevelEnum
import com.wingify.ServiceContainer
import com.wingify.enums.EventEnum
import com.wingify.models.ErrorLogSamplingKeys
import com.wingify.services.LoggerService

/**
 * Utility functions for handling debugger service operations including
 * filtering sensitive properties and extracting decision keys.
 */

private val troubleshootingSendDepth = ThreadLocal<Int>()

private val troubleshootingFeedbackLogKeys = setOf(
    "BATCH_PROCESSING_FINISHED",
    "BATCH_UPLOAD_ERROR",
    "COLLECT_RESPONSE_BATCH_ECHO_IGNORED",
)

/**
 * True for nested send and batch-flush keys so a failed debug POST cannot enqueue another.
 *
 * @param messageKey `msg_t` of the event being sent; `null` is never a feedback key.
 * @return `true` when this send must stay local.
 */
internal fun shouldSkipTroubleshootingUpload(messageKey: String?): Boolean {
    if ((troubleshootingSendDepth.get() ?: 0) > 0) return true
    return messageKey != null && messageKey in troubleshootingFeedbackLogKeys
}

/**
 * Marks the current thread as inside a debug upload so nested logs stay local.
 *
 * @param T Return type of [block].
 * @param block Work that performs the debug POST.
 * @return Result of [block].
 */
internal fun <T> withTroubleshootingUpload(block: () -> T): T {
    val nextDepth = (troubleshootingSendDepth.get() ?: 0) + 1
    troubleshootingSendDepth.set(nextDepth)
    try {
        return block()
    } finally {
        if (nextDepth <= 1) {
            troubleshootingSendDepth.remove()
        } else {
            troubleshootingSendDepth.set(nextDepth - 1)
        }
    }
}

/**
 * Extracts only the required fields from a decision object.
 * @param decisionObj The decision object to extract fields from
 * @return A map containing only rolloutKey and experimentKey if they exist
 */
fun extractDecisionKeys(decisionObj: Map<String, Any> = emptyMap()): Map<String, Any> {
    val extractedKeys = mutableMapOf<String, Any>()

    // Extract rolloutKey if present
    decisionObj["rolloutId"]?.let { rolloutId ->
        extractedKeys["rId"] = rolloutId
    }

    decisionObj["rolloutVariationId"]?.let { rolloutVariationId ->
        extractedKeys["rvId"] = rolloutVariationId
    }

    // Extract experimentKey if present
    decisionObj["experimentId"]?.let { experimentId ->
        extractedKeys["eId"] = experimentId
    }

    // Extract experimentVariationId if present
    decisionObj["experimentVariationId"]?.let { experimentVariationId ->
        extractedKeys["evId"] = experimentVariationId
    }

    return extractedKeys
}

/**
 * Sends a `vwo_sdkDebug` event to the server.
 *
 * For debug events whose `msg_t` is in [ErrorLogSamplingKeys.sampled], the event is only
 * subject to sampling when `alwaysApplySampling.client` is true (`sampling.debug.client` from
 * DaCDN settings). When that flag is false or missing, sampled keys are always sent.
 * Keys not listed in [ErrorLogSamplingKeys.sampled] are sent without sampling.
 * Nested send and batch flush keys stay local so a failed debug POST cannot enqueue another.
 *
 * @param eventProps The properties for the debug event (must include `msg_t` for error keys).
 * @param serviceContainer ServiceContainer for account-specific settings and context.
 */
fun sendDebugEventToVWO(
    eventProps: Map<String, Any> = emptyMap(),
    serviceContainer: ServiceContainer,
) {
    val messageKey = eventProps["msg_t"] as? String
    if (shouldSkipTroubleshootingUpload(messageKey)) return

    if (serviceContainer.panicManager.isPanicActive()) {
        LoggerService.log(
            level = LogLevelEnum.INFO,
            key = "API_BLOCKED_BY_PANIC_MODE",
            map = mapOf("apiName" to "debug"),
            serviceContainer = serviceContainer
        )
        return
    }

    try {
        withTroubleshootingUpload {
            if (ErrorLogSamplingKeys.isSampled(messageKey)) {
                if (!InternalEventSamplingUtil.isSampledDebugEventQualified(serviceContainer.getSettings())) {
                    return@withTroubleshootingUpload
                }
            }

            val properties = NetworkUtil.Companion.getEventsBaseProperties(
                EventEnum.VWO_DEBUGGER_EVENT.value,
                null,
                null,
                serviceContainer
            )
            val payload = NetworkUtil.Companion.getDebuggerEventPayload(eventProps, serviceContainer)
            NetworkUtil.Companion.sendMessagingEvent(
                properties,
                payload,
                serviceContainer,
                EventEnum.VWO_DEBUGGER_EVENT.value
            )
        }
    } catch (e: Exception) {
        // Silently catch any exceptions to prevent disrupting normal flow
    }
}

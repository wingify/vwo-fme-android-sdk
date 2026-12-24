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
package com.wingify.services

import com.wingify.ServiceContainer
import com.wingify.WingifyClient
import com.wingify.models.user.WingifyUserContext
import com.wingify.packages.logger.core.LogManager
import com.vwo.packages.logger.enums.LogLevelEnum
import com.wingify.utils.DataTypeUtil.filterStringMap
import com.wingify.utils.LogMessageUtil
import com.wingify.utils.UUIDUtils
import com.wingify.utils.UserIdUtil

/**
 * Provides logging functionality.
 *
 * This class is responsible for handling logging operations, allowing the application to record
 * events, messages,and errors for debugging and monitoring purposes.
 */
class LoggerService(private val config: Map<String, Any>, val serviceContainer: ServiceContainer) {

    internal var logManager = LogManager(config, serviceContainer)

    init {
        // read the log files
        debugMessages = readLogFiles("assets/debug-messages.json")
        infoMessages = readLogFiles("assets/info-messages.json")
        errorMessages = readLogFiles("assets/error-messages.json")
        warningMessages = readLogFiles("assets/warn-messages.json")
        traceMessages = readLogFiles("assets/trace-messages.json")
    }

    /**
     * Reads the log files and returns the messages in a map.
     */
    private fun readLogFiles(fileName: String): Map<String, String> {
        try {
            val inputStream = this.javaClass.classLoader?.getResourceAsStream(fileName)
            val jsonString = inputStream?.bufferedReader().use { it?.readText() } ?: "{}"
            val values = WingifyClient.objectMapper.readValue(jsonString, MutableMap::class.java)
            return filterStringMap(values)
        } catch (ex: Exception) {
            ex.printStackTrace()
        }

        return HashMap()
    }

    /**
     * Emits a templated message locally; does not upload.
     *
     * @param level Destination log level.
     * @param key Template key in the matching message file.
     * @param map Placeholder substitutions; `null` if none.
     */
    fun log(level: LogLevelEnum, key: String, map: Map<String?, String?>?) {
        when (level) {
            LogLevelEnum.DEBUG -> logManager.debug(
                LogMessageUtil.buildMessage(debugMessages[key], map)
            )

            LogLevelEnum.INFO -> logManager.info(
                LogMessageUtil.buildMessage(infoMessages[key], map)
            )

            LogLevelEnum.TRACE -> logManager.trace(
                LogMessageUtil.buildMessage(traceMessages[key], map)
            )

            LogLevelEnum.WARN -> logManager.warn(
                LogMessageUtil.buildMessage(warningMessages[key], map)
            )

            else -> logManager.error(LogMessageUtil.buildMessage(errorMessages[key], map))
        }
    }

    /**
     * Emits a raw message locally; does not upload.
     *
     * @param level Destination log level; `null` is treated as error.
     * @param message Already-rendered text.
     */
    fun log(level: LogLevelEnum?, message: String?) {
        when (level) {
            LogLevelEnum.DEBUG -> logManager.debug(message)
            LogLevelEnum.INFO -> logManager.info(message)
            LogLevelEnum.TRACE -> logManager.trace(message)
            LogLevelEnum.WARN -> logManager.warn(message)
            else -> logManager.error(message)
        }
    }

    companion object {
        private const val DEBUG_UUID_KEY = "uuid"

        var debugMessages = emptyMap<String, String>()
        var errorMessages = emptyMap<String, String>()
        var infoMessages = emptyMap<String, String>()
        var warningMessages = emptyMap<String, String>()
        var traceMessages = emptyMap<String, String>()

        /**
         * Logs a message with the specified log level, key, and optional parameters.
         * @param level The log level for the message.
         * @param key The key of the message to log.
         * @param map Optional parameters to replace placeholders in the message.
         */
        fun log(
            level: LogLevelEnum,
            key: String,
            map: Map<String?, String?>?,
            serviceContainer: ServiceContainer?
        ) {
            val logManager = serviceContainer?.getLoggerService()?.logManager ?: return
            when (level) {
                LogLevelEnum.DEBUG -> logManager.debug(
                    LogMessageUtil.buildMessage(debugMessages[key], map)
                )

                LogLevelEnum.INFO -> logManager.info(
                    LogMessageUtil.buildMessage(infoMessages[key], map)
                )

                LogLevelEnum.TRACE -> logManager.trace(
                    LogMessageUtil.buildMessage(traceMessages[key], map)
                )

                LogLevelEnum.WARN -> logManager.warn(
                    LogMessageUtil.buildMessage(warningMessages[key], map)
                )

                else -> logManager.error(LogMessageUtil.buildMessage(errorMessages[key], map))
            }
        }

        /**
         * Logs a message with the specified log level and message string.
         *
         * @param level The log level for the message.
         * @param message The message string to log.
         */
        @JvmStatic
        fun log(
            level: LogLevelEnum?, message: String?, serviceContainer: ServiceContainer?
        ) {
            val logManager = serviceContainer?.getLoggerService()?.logManager ?: return
            when (level) {
                LogLevelEnum.DEBUG -> logManager.debug(message)
                LogLevelEnum.INFO -> logManager.info(message)
                LogLevelEnum.TRACE -> logManager.trace(message)
                LogLevelEnum.WARN -> logManager.warn(message)
                else -> logManager.error(message)
            }
        }

        /**
         * Middleware method that stores error in DebuggerService and logs it.
         * @param key The template string for the error message.
         * @param data Data to be used in the template.
         * @param debugData Additional debug data to be sent.
         * @param shouldSendToVWO Whether to send the error to VWO.
         */
        fun errorLog(
            key: String,
            data: Map<String, Any>? = null,
            debugData: Map<String, Any>? = null,
            shouldSendToVWO: Boolean = true,
            serviceContainer: ServiceContainer?
        ) {
            try {

                val logManager = serviceContainer?.getLoggerService()?.logManager ?: return
                logManager.errorLog(key, data, debugData, shouldSendToVWO)
            } catch (e: Exception) {
                log(LogLevelEnum.DEBUG, "Got error while logging error $e", serviceContainer)
            }
        }

        /**
         * Debug log that also uploads when troubleshooting is on for this user.
         *
         * @param key Template key for the message.
         * @param data Template substitutions; `null` if none.
         * @param debugData Extra upload fields; `null` if none.
         * @param context User used to resolve the troubleshooting uuid; `null` for account-level.
         * @param serviceContainer SDK container; no-op when `null`.
         */
        fun debugLog(
            key: String,
            data: Map<String, Any>? = null,
            debugData: Map<String, Any>? = null,
            context: WingifyUserContext? = null,
            serviceContainer: ServiceContainer?
        ) {
            logAndUploadIfQualified(
                LogLevelEnum.DEBUG,
                key,
                data,
                debugData,
                context,
                serviceContainer
            )
        }

        /**
         * Info log that also uploads when troubleshooting is on for this user.
         *
         * @param key Template key for the message.
         * @param data Template substitutions; `null` if none.
         * @param debugData Extra upload fields; `null` if none.
         * @param context User used to resolve the troubleshooting uuid; `null` for account-level.
         * @param serviceContainer SDK container; no-op when `null`.
         */
        fun infoLog(
            key: String,
            data: Map<String, Any>? = null,
            debugData: Map<String, Any>? = null,
            context: WingifyUserContext? = null,
            serviceContainer: ServiceContainer?
        ) {
            logAndUploadIfQualified(
                LogLevelEnum.INFO,
                key,
                data,
                debugData,
                context,
                serviceContainer
            )
        }

        /**
         * Resolves the troubleshooting uuid, then logs and uploads only if troubleshooting is on for it.
         *
         * @param level DEBUG or INFO.
         * @param key Template key for the message.
         * @param data Template substitutions; `null` if none.
         * @param debugData Extra upload fields; `null` if none.
         * @param context User used to resolve the troubleshooting uuid; `null` for account-level.
         * @param serviceContainer SDK container; no-op when `null`.
         */
        private fun logAndUploadIfQualified(
            level: LogLevelEnum,
            key: String,
            data: Map<String, Any>?,
            debugData: Map<String, Any>?,
            context: WingifyUserContext?,
            serviceContainer: ServiceContainer?,
        ) {
            try {
                val container = serviceContainer ?: return
                val logManager = container.getLoggerService()?.logManager ?: return
                val uuid = resolveTroubleshootingUuid(context, debugData, container)
                val shouldSendToVWO = container.isTroubleshootingEnabledForUuid(uuid)
                val uploadDebugData = debugDataWithUuid(debugData, uuid)
                if (level == LogLevelEnum.DEBUG) {
                    logManager.debugLog(key, data, uploadDebugData, shouldSendToVWO)
                } else {
                    logManager.infoLog(key, data, uploadDebugData, shouldSendToVWO)
                }
            } catch (e: Exception) {
                val levelName = level.name.lowercase()
                log(LogLevelEnum.DEBUG, "Got error while logging $levelName $e", serviceContainer)
            }
        }

        /**
         * Prefers a uuid already in debugData; otherwise hashes the user or device id.
         * Omitted or empty userIds still uploads; a missing user stays at account level.
         *
         * @param context User to hash when debugData has no uuid; `null` stays account-level.
         * @param debugData Existing metadata that may already contain `uuid`.
         * @param serviceContainer Account id source for hashing.
         * @return Hashed uuid, or `null` when neither debugData nor a user/device id is available.
         */
        private fun resolveTroubleshootingUuid(
            context: WingifyUserContext?,
            debugData: Map<String, Any>?,
            serviceContainer: ServiceContainer,
        ): String? {
            val existingUuid = debugData.stringOrNull(DEBUG_UUID_KEY)?.takeIf { it.isNotBlank() }
            if (existingUuid != null) return existingUuid

            val userContext = context ?: return null
            val userId = UserIdUtil.userIdOrDeviceId(userContext, serviceContainer.getInitOptions())
                ?.takeIf { it.isNotEmpty() }
                ?: return null
            return UUIDUtils.getUUID(
                userId,
                serviceContainer.getSettingsManager()?.accountId?.toString(),
            )
        }

        /**
         * Ensures debug metadata carries the troubleshooting uuid without mutating a singleton map.
         *
         * @param debugData Existing metadata, possibly an immutable singleton map.
         * @param uuid Uuid to attach when missing; ignored when blank.
         * @return Metadata that contains `uuid`, or the original map when [uuid] is blank.
         */
        private fun debugDataWithUuid(
            debugData: Map<String, Any>?,
            uuid: String?,
        ): Map<String, Any>? {
            if (debugData.stringOrNull(DEBUG_UUID_KEY)?.isNotBlank() == true) return debugData
            if (uuid.isNullOrBlank()) return debugData
            if (debugData is MutableMap<*, *>) {
                try {
                    @Suppress("UNCHECKED_CAST")
                    (debugData as MutableMap<String, Any>)[DEBUG_UUID_KEY] = uuid
                    return debugData
                } catch (_: UnsupportedOperationException) {
                    // mapOf() with one entry is a Java singleton map
                }
            }
            return (debugData ?: emptyMap()) + (DEBUG_UUID_KEY to uuid)
        }

        private fun Map<String, Any>?.stringOrNull(key: String): String? =
            this?.get(key) as? String

        /**
         * Renders a templated log message for [level] without emitting it.
         *
         * @param level Selects which message catalog to use.
         * @param key Template key.
         * @param map Placeholder substitutions.
         * @return Rendered message, or `null` when the key is missing.
         */
        fun getMessage(level: LogLevelEnum, key: String, map: Map<String?, String?>): String? {
            return when (level) {
                LogLevelEnum.DEBUG -> LogMessageUtil.buildMessage(debugMessages[key], map)
                LogLevelEnum.INFO -> LogMessageUtil.buildMessage(infoMessages[key], map)
                LogLevelEnum.TRACE -> LogMessageUtil.buildMessage(traceMessages[key], map)
                LogLevelEnum.WARN -> LogMessageUtil.buildMessage(warningMessages[key], map)
                else -> LogMessageUtil.buildMessage(errorMessages[key], map)
            }
        }
    }
}
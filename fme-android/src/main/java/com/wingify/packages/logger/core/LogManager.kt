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
package com.wingify.packages.logger.core

import com.wingify.ServiceContainer
import com.wingify.enums.DebuggerCategoryEnum
import com.wingify.interfaces.logger.ILogManager
import com.wingify.interfaces.logger.LogTransport
import com.wingify.packages.logger.Logger
import com.vwo.packages.logger.enums.LogLevelEnum
import com.wingify.packages.logger.transports.LogcatTransport
import com.wingify.services.LoggerService.Companion.debugMessages
import com.wingify.services.LoggerService.Companion.errorMessages
import com.wingify.services.LoggerService.Companion.infoMessages
import com.wingify.utils.LogMessageUtil.buildMessage
import com.wingify.utils.dispatchTroubleshootingLog
import com.wingify.utils.sendDebugEventToVWO
import com.wingify.utils.troubleshootingEventMap
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.UUID

/**
 * Manages logging configurations and transports.
 *
 * This class is responsible for initializing and managing the logging system,including configuring loglevels, transports, and formatting. It provides methods for adding transports, retrieving log details, and logging messages at various levels.
 */
class LogManager(override val config: Map<String, Any>, val serviceContainer: ServiceContainer) :
    Logger(), ILogManager {

    override val transportManager: LogTransportManager = LogTransportManager(config, this)

    override val name: String = config["name"] as? String ?: "VWO Logger"

    override val requestId: String = UUID.randomUUID().toString()

    override val level: LogLevelEnum by lazy {
        val defaultLogLevel = LogLevelEnum.ERROR
        try {
            val level = (config["level"] as? String?)?.uppercase(Locale.getDefault())
            level?.let { LogLevelEnum.valueOf(it) } ?: defaultLogLevel
        } catch (e: Exception) {
            defaultLogLevel
        }
    }

    private val transports: List<Map<String, Any>> = ArrayList()

    override val prefix: String = (config["prefix"] as? String) ?: "VWO-SDK"

    val dateTimeForm = SimpleDateFormat(
        (config["dateTimeFormat"] as? String) ?: "yyyy-MM-dd'T'HH:mm:ss.SSSZ",
        Locale.getDefault()
    )

    private val storedMessages = mutableSetOf<String>()

    init {
        handleTransports()
    }

    /**
     * Initializes and configures log transports.
     *
     * If a list of transports is provided in the configuration, it adds them.Otherwise, it adds a default `LogcatTransport`.
     */
    private fun handleTransports() {
        val transportList = config["transports"] as? List<Map<String, Any>>
        if (!transportList.isNullOrEmpty()) {
            addTransports(transportList)
        } else {
            val defaultTransport = LogcatTransport(level, serviceContainer.getInitOptions())
            val defaultTransportMap = mutableMapOf<String, Any>()
            defaultTransportMap["defaultTransport"] = defaultTransport
            addTransport(defaultTransportMap)
        }
    }

    /**
     * Adds a single log transport.
     *
     * @param transport A map containing the transport instance.
     */
    override fun addTransport(transport: Map<String, Any>) {
        transportManager.addTransport(transport["defaultTransport"] as LogTransport?)
    }

    /**
     * Adds multiple log transports.
     *
     * @param transports A list of maps, each containing a transport instance.
     */
    override fun addTransports(transports: List<Map<String, Any>>) {
        for (transport in transports) {
            addTransport(transport)
        }
    }

    /**
     * Retrieves the date and time format used for logging.
     *
     * @return The date and time format string.
     */
    override fun getDateTimeFormat(): String {
        return dateTimeForm.toPattern()
    }

    /**
     * Retrieves the list of transports.
     *
     * @return The list of transports.
     */
    override fun getTransports(): List<Map<String, Any>> {
        return transports
    }

    /**
     * Retrieves a specific transport.
     *
     * @return The transport or null if not found.
     */
    override fun getTransport(): Map<String, Any>? {
        // This method needs more context, currently returning null.
        return null
    }

    /**
     * Logs a trace message.
     *
     * @param message The message to log.
     */
    override fun trace(message: String?) {
        transportManager.trace(message)
    }

    /**
     * Logs a debug message.
     *
     * @param message The message to log.
     */
    override fun debug(message: String?) {
        transportManager.debug(message)
    }

    /**
     * Logs an info message.
     *
     * @param message The message to log.
     */
    override fun info(message: String?) {
        transportManager.info(message)
    }

    /**
     * Logs a warning message.
     *
     * @param message The message to log.
     */
    override fun warn(message: String?) {
        transportManager.warn(message)
    }

    /**
     * Logs an error message.
     *
     * @param message The message to log.
     */
    override fun error(message: String?) {
        transportManager.error(message)
    }

    /**
     * Middleware method that stores error in DebuggerService and logs it.
     * @param key The template string for the error message.
     * @param data Data to be used in the template.
     * @param debugData Additional debug data to be sent.
     * @param shouldSendToVWO Whether to send the error to VWO.
     */
    override fun errorLog(
        key: String,
        data: Map<String, Any>?,
        debugData: Map<String, Any>?,
        shouldSendToVWO: Boolean
    ) {
        val message = buildMessage(errorMessages[key], data as Map<String?, Any?>?)
        error(message)

        uploadToWingifyIfQualified(
            shouldSendToVWO = shouldSendToVWO,
            debugData = debugData,
            data = data,
            key = key,
            message = message,
            category = DebuggerCategoryEnum.ERROR.key,
            type = com.wingify.enums.LogLevelEnum.ERROR.name
        )
    }

    /**
     * Local debug log, uploaded only when troubleshooting qualifies.
     *
     * @param key Template key for the message.
     * @param data Substitutions for the template; `null` if none.
     * @param debugData Extra fields uploaded with the event; `null` if none.
     * @param shouldSendToVWO `true` to attempt upload; the gate may still skip it.
     */
    override fun debugLog(
        key: String,
        data: Map<String, Any>?,
        debugData: Map<String, Any>?,
        shouldSendToVWO: Boolean
    ) {
        logAndMaybeUpload(LogLevelEnum.DEBUG, key, data, debugData, shouldSendToVWO)
    }

    /**
     * Local info log, uploaded only when troubleshooting qualifies.
     *
     * @param key Template key for the message.
     * @param data Substitutions for the template; `null` if none.
     * @param debugData Extra fields uploaded with the event; `null` if none.
     * @param shouldSendToVWO `true` to attempt upload; the gate may still skip it.
     */
    override fun infoLog(
        key: String,
        data: Map<String, Any>?,
        debugData: Map<String, Any>?,
        shouldSendToVWO: Boolean
    ) {
        logAndMaybeUpload(LogLevelEnum.INFO, key, data, debugData, shouldSendToVWO)
    }

    /**
     * Writes the templated message locally, then uploads it as a troubleshooting event when asked.
     *
     * @param level DEBUG or INFO catalog to render from.
     * @param key Template key for the message.
     * @param data Substitutions for the template; `null` if none.
     * @param debugData Extra fields uploaded with the event; `null` if none.
     * @param shouldSendToVWO `true` to attempt upload; the gate may still skip it.
     */
    private fun logAndMaybeUpload(
        level: LogLevelEnum,
        key: String,
        data: Map<String, Any>?,
        debugData: Map<String, Any>?,
        shouldSendToVWO: Boolean,
    ) {
        val isDebug = level == LogLevelEnum.DEBUG
        val template = if (isDebug) debugMessages[key] else infoMessages[key]
        val message = buildMessage(template, data as Map<String?, Any?>?)
        if (isDebug) debug(message) else info(message)
        if (!shouldSendToVWO) return
        val eventLevel = if (isDebug) {
            com.wingify.enums.LogLevelEnum.DEBUG
        } else {
            com.wingify.enums.LogLevelEnum.INFO
        }
        val props = troubleshootingEventMap(key, message ?: "", data, debugData, eventLevel)
        dispatchTroubleshootingLog(
            configuration = serviceContainer.getSettings()?.troubleshooting,
            userUuid = (debugData?.get("uuid") as? String)?.takeIf { it.isNotBlank() },
            eventProps = props,
            send = { sendDebugEventToVWO(it, serviceContainer) },
        )
    }

    /**
     * Uploads an error debug event when [shouldSendToVWO] is true.
     *
     * @param shouldSendToVWO `false` skips the upload.
     * @param debugData Extra fields merged into the event; `null` if none.
     * @param data Template substitutions merged into the event; `null` if none.
     * @param key Message template key (`msg_t`).
     * @param message Rendered log text (`msg`); empty string when `null`.
     * @param category Debugger category (`cg`).
     * @param type Log level name (`lt`).
     */
    private fun uploadToWingifyIfQualified(
        shouldSendToVWO: Boolean,
        debugData: Map<String, Any>?,
        data: Map<String, Any>?,
        key: String,
        message: String?,
        category: String,
        type: String,
    ) {
        if (!shouldSendToVWO) return

        val debugEventProps = mutableMapOf<String, Any>()
        debugData?.let { debugEventProps.putAll(it) }
        data?.let { debugEventProps.putAll(it) }
        debugEventProps["msg_t"] = key
        debugEventProps["lt"] = type
        debugEventProps["cg"] = category
        debugEventProps["msg"] = message ?: ""

        sendDebugEventToVWO(debugEventProps, serviceContainer)
    }

}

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
package com.wingify.packages.network_layer.client

import com.wingify.constants.Constants.SETTINGS_ENDPOINT
import com.wingify.enums.UrlEnum
import com.wingify.packages.network_layer.models.RequestModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import kotlin.concurrent.thread

class NetworkClientTest {

    private val client = NetworkClient()

    @Test
    fun `GET accepts gateway check-attribute JSON content type`() {
        LocalHttpServer("application/json; charset=utf-8", "true").use { server ->
            val response = client.GET(checkAttributeRequest(server.port), null)

            assertNull(response.error)
            assertEquals(200, response.statusCode)
            assertEquals("true", response.data)
        }
    }

    @Test
    fun `GET accepts DaCDN check-attribute javascript content type`() {
        LocalHttpServer("application/javascript", "false").use { server ->
            val response = client.GET(checkAttributeRequest(server.port), null)

            assertNull(response.error)
            assertEquals("false", response.data)
        }
    }

    @Test
    fun `GET still accepts JSON for settings`() {
        LocalHttpServer("application/json; charset=utf-8", """{"ok":true}""").use { server ->
            val response = client.GET(
                request(
                    port = server.port,
                    path = SETTINGS_ENDPOINT,
                    expectedResponseType = "application/json"
                ),
                null
            )

            assertNull(response.error)
            assertEquals("""{"ok":true}""", response.data)
        }
    }

    @Test
    fun `check-attribute accepts JSON even when javascript is expected`() {
        assertTrue(
            NetworkClient.isAcceptedGetContentType(
                contentType = "application/json; charset=utf-8",
                expectedResponseType = "application/javascript",
                path = UrlEnum.ATTRIBUTE_CHECK.url
            )
        )
    }

    @Test
    fun `check-attribute accepts javascript content type`() {
        assertTrue(
            NetworkClient.isAcceptedGetContentType(
                contentType = "application/javascript; charset=utf-8",
                expectedResponseType = "application/javascript",
                path = UrlEnum.ATTRIBUTE_CHECK.url
            )
        )
    }

    @Test
    fun `check-attribute rejects unrelated content type`() {
        assertFalse(
            NetworkClient.isAcceptedGetContentType(
                contentType = "text/plain",
                expectedResponseType = "application/javascript",
                path = UrlEnum.ATTRIBUTE_CHECK.url
            )
        )
    }

    @Test
    fun `non list GET still requires the expected content type`() {
        assertFalse(
            NetworkClient.isAcceptedGetContentType(
                contentType = "application/javascript",
                expectedResponseType = "application/json",
                path = SETTINGS_ENDPOINT
            )
        )
    }

    @Test
    fun `missing content type is rejected`() {
        assertFalse(
            NetworkClient.isAcceptedGetContentType(
                contentType = null,
                expectedResponseType = "application/json",
                path = SETTINGS_ENDPOINT
            )
        )
    }

    private fun checkAttributeRequest(port: Int): RequestModel =
        request(
            port = port,
            path = UrlEnum.ATTRIBUTE_CHECK.url,
            expectedResponseType = "application/javascript"
        )

    private fun request(port: Int, path: String, expectedResponseType: String): RequestModel =
        RequestModel(
            url = "127.0.0.1",
            method = "GET",
            path = path,
            query = null,
            body = null,
            headers = null,
            scheme = "http",
            port = port,
            expectedResponseType = expectedResponseType
        )

    private class LocalHttpServer(
        contentType: String,
        body: String,
    ) : AutoCloseable {
        private val serverSocket = ServerSocket(0)
        val port: Int = serverSocket.localPort

        init {
            thread(isDaemon = true) {
                while (!serverSocket.isClosed) {
                    try {
                        serverSocket.accept().use { socket ->
                            BufferedReader(InputStreamReader(socket.getInputStream())).run {
                                while (true) {
                                    val line = readLine() ?: break
                                    if (line.isEmpty()) break
                                }
                            }
                            val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
                            val headers = buildString {
                                append("HTTP/1.1 200 OK\r\n")
                                append("Content-Type: $contentType\r\n")
                                append("Content-Length: ${bodyBytes.size}\r\n")
                                append("Connection: close\r\n")
                                append("\r\n")
                            }
                            socket.getOutputStream().use { output ->
                                output.write(headers.toByteArray(StandardCharsets.US_ASCII))
                                output.write(bodyBytes)
                            }
                        }
                    } catch (_: Exception) {
                        break
                    }
                }
            }
        }

        override fun close() {
            serverSocket.close()
        }
    }
}

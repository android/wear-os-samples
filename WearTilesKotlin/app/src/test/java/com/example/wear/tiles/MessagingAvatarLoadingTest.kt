/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.example.wear.tiles

import android.content.Intent
import android.os.Looper
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.expression.VersionBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileCallback
import androidx.wear.tiles.TileData
import androidx.wear.tiles.TileProvider
import androidx.wear.tiles.TileRequestData
import androidx.wear.tiles.TileService
import androidx.wear.tiles.proto.TileProto
import com.example.wear.tiles.messaging.AvatarSource
import com.example.wear.tiles.messaging.Contact
import com.example.wear.tiles.messaging.MessagingTileService
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MessagingAvatarLoadingTest {
    private fun buildTileRequestData(
        tileId: Int,
        major: Int,
        minor: Int
    ): TileRequestData {
        val deviceParams =
            DeviceParametersBuilders.DeviceParameters
                .Builder()
                .setScreenWidthDp(227)
                .setScreenHeightDp(227)
                .setScreenDensity(2f)
                .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_ROUND)
                .setRendererSchemaVersion(
                    VersionBuilders.VersionInfo
                        .Builder()
                        .setMajor(major)
                        .setMinor(minor)
                        .build()
                ).build()
        val request =
            RequestBuilders.TileRequest
                .Builder()
                .setTileId(tileId)
                .setDeviceConfiguration(deviceParams)
                .build()
        return TileRequestData(
            request.toProto().toByteArray(),
            TileRequestData.VERSION_PROTOBUF
        )
    }

    private fun bindTileProvider(service: TileService): TileProvider {
        val binder = service.onBind(Intent(TileService.ACTION_BIND_TILE_PROVIDER))
        assertNotNull("TileService.onBind must return binder", binder)
        return TileProvider.Stub.asInterface(binder)
    }

    private fun awaitTileData(
        provider: TileProvider,
        tileId: Int,
        major: Int,
        minor: Int,
        timeoutMs: Long = 5_000L
    ): TileData? {
        val received = AtomicReference<TileData?>(null)
        val latch = CountDownLatch(1)
        provider.onTileRequest(
            tileId,
            buildTileRequestData(tileId, major, minor),
            object : TileCallback.Stub() {
                override fun updateTileData(tileData: TileData) {
                    received.set(tileData)
                    latch.countDown()
                }
            }
        )
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (latch.count > 0 && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (latch.await(50, TimeUnit.MILLISECONDS)) break
        }
        shadowOf(Looper.getMainLooper()).idle()
        return received.get()
    }

    private fun setContactsField(
        service: MessagingTileService,
        contacts: List<Contact>
    ) {
        val field = MessagingTileService::class.java.getDeclaredField("contacts")
        field.isAccessible = true
        field.set(service, contacts)
    }

    @Test
    fun messagingTileService_tricklingNetworkAvatar_completesBeforeRendererTimeoutWithFallback() {
        val stopServer = AtomicBoolean(false)
        ServerSocket(0).use { server ->
            val serverThread =
                thread(isDaemon = true) {
                    try {
                        while (!stopServer.get()) {
                            val socket = server.accept()
                            thread(isDaemon = true) {
                                socket.use { s ->
                                    val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                                    while (true) {
                                        val line = reader.readLine() ?: break
                                        if (line.isEmpty()) break
                                    }
                                    val out = s.getOutputStream()
                                    out.write(
                                        (
                                            "HTTP/1.1 200 OK\r\n" +
                                                "Content-Type: image/jpeg\r\n" +
                                                "Content-Length: 1000\r\n" +
                                                "\r\n"
                                        ).toByteArray()
                                    )
                                    out.flush()
                                    // Trickle 1 byte every 5 s (stays under OkHttp's default 10 s readTimeout).
                                    for (i in 0 until 6) {
                                        if (stopServer.get()) break
                                        try {
                                            Thread.sleep(5_000)
                                            out.write(0xFF)
                                            out.flush()
                                        } catch (_: Exception) {
                                            break
                                        }
                                    }
                                }
                            }
                        }
                    } catch (_: SocketException) {
                        // Server closed on test teardown
                    }
                }

            try {
                val controller = Robolectric.buildService(MessagingTileService::class.java).create()
                val service = controller.get()
                setContactsField(
                    service,
                    listOf(
                        Contact(
                            0,
                            "AC",
                            "Ali C",
                            AvatarSource.Network("http://127.0.0.1:${server.localPort}/ali.jpg")
                        ),
                        Contact(1, "JV", "Jyoti V", AvatarSource.None)
                    )
                )

                val provider = bindTileProvider(service)
                val startMs = System.currentTimeMillis()
                val tileData = awaitTileData(provider, tileId = 7, major = 1, minor = 600, timeoutMs = 21_000L)
                val elapsedMs = System.currentTimeMillis() - startMs

                assertNotNull(
                    "MessagingTileService hung past 20 s renderer deadline (${elapsedMs}ms) " +
                        "on trickling avatar instead of returning offline fallback",
                    tileData
                )
                assertTrue(
                    "MessagingTileService took ${elapsedMs}ms, exceeding 10 s recommended budget",
                    elapsedMs < 10_000L
                )
                val tileProto = TileProto.Tile.parseFrom(tileData!!.contents)
                val inlineRes = ResourceBuilders.Resources.fromProto(tileProto.resources).idToImageMapping
                assertTrue(
                    "Expected offline fallback resource in V2 inline resources",
                    inlineRes.containsKey("contact:0")
                )
                controller.destroy()
            } finally {
                stopServer.set(true)
                server.close()
                serverThread.join(1_000)
            }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun messagingTileService_networkJpegAvatar_decodesInlineRgb565() {
        val jpegBytes = File("src/main/res/drawable-nodpi/ali.jpg").readBytes()
        val stopServer = AtomicBoolean(false)
        ServerSocket(0).use { server ->
            val serverThread =
                thread(isDaemon = true) {
                    try {
                        while (!stopServer.get()) {
                            val socket = server.accept()
                            socket.use { s ->
                                val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                                while (true) {
                                    val line = reader.readLine() ?: break
                                    if (line.isEmpty()) break
                                }
                                val out = s.getOutputStream()
                                val header =
                                    "HTTP/1.1 200 OK\r\n" +
                                        "Content-Type: image/jpeg\r\n" +
                                        "Content-Length: ${jpegBytes.size}\r\n" +
                                        "\r\n"
                                out.write(header.toByteArray())
                                out.write(jpegBytes)
                                out.flush()
                            }
                        }
                    } catch (_: SocketException) {
                        // Server closed on test teardown
                    }
                }
            try {
                val controller = Robolectric.buildService(MessagingTileService::class.java).create()
                val service = controller.get()
                setContactsField(
                    service,
                    listOf(
                        Contact(
                            0,
                            "AC",
                            "Ali C",
                            AvatarSource.Network("http://127.0.0.1:${server.localPort}/ali.jpg")
                        )
                    )
                )
                val provider = bindTileProvider(service)
                val tileData = awaitTileData(provider, tileId = 55, major = 1, minor = 600)
                assertNotNull(tileData)
                val tileProto = TileProto.Tile.parseFrom(tileData!!.contents)
                val resMap = ResourceBuilders.Resources.fromProto(tileProto.resources).idToImageMapping
                val img = resMap["contact:0"]
                val logs =
                    ShadowLog
                        .getLogs()
                        .filter { it.tag == "ImageLoader" }
                        .joinToString("\n") { "${it.tag}: ${it.msg} ${it.throwable}" }
                assertNotNull("Expected decoded inline image resource for contact:0. Logs:\n$logs", img)
                assertNotNull("Expected InlineImageResource payload. Logs:\n$logs", img!!.inlineResource)
                assertEquals(
                    ResourceBuilders.IMAGE_FORMAT_RGB_565,
                    img.inlineResource!!.format
                )
                controller.destroy()
            } finally {
                stopServer.set(true)
                server.close()
                serverThread.join(1_000)
            }
        }
    }
}

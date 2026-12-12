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

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.expression.VersionBuilders
import androidx.wear.tiles.EventBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileCallback
import androidx.wear.tiles.TileData
import androidx.wear.tiles.TileProvider
import androidx.wear.tiles.TileRemoveEventData
import androidx.wear.tiles.TileRequestData
import androidx.wear.tiles.TileService
import com.example.wear.tiles.messaging.AvatarSource
import com.example.wear.tiles.messaging.Contact
import com.example.wear.tiles.messaging.MessagingTileService
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MessagingTileScopeCancellationTest {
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

    private fun setContactsField(
        service: MessagingTileService,
        contacts: List<Contact>
    ) {
        val field = MessagingTileService::class.java.getDeclaredField("contacts")
        field.isAccessible = true
        field.set(service, contacts)
    }

    private fun savedResourcesPrefs(context: Context) =
        context.getSharedPreferences("saved_resources_shared_preferences", Context.MODE_PRIVATE)

    @Test
    @Config(sdk = [30, 33, 34, 36])
    fun messagingTileService_removedAndDestroyedMidFetch_cancelsWorkAndDoesNotWriteStalePrefs() {
        val requestReceived = CountDownLatch(1)
        val releaseServer = CountDownLatch(1)
        val stopServer = AtomicBoolean(false)

        ServerSocket(0).use { server ->
            val serverThread =
                thread(isDaemon = true) {
                    try {
                        val socket = server.accept()
                        socket.use { s ->
                            val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                            }
                            requestReceived.countDown()
                            releaseServer.await(5, TimeUnit.SECONDS)
                            try {
                                val out = s.getOutputStream()
                                out.write(
                                    (
                                        "HTTP/1.1 500 Internal Server Error\r\n" +
                                            "Content-Length: 0\r\n" +
                                            "\r\n"
                                    ).toByteArray()
                                )
                                out.flush()
                            } catch (_: Exception) {
                                // Expected when client cancels socket on destroy
                            }
                        }
                    } catch (_: SocketException) {
                        // Server closed
                    }
                }

            try {
                val controller = Robolectric.buildService(MessagingTileService::class.java).create()
                val service = controller.get()
                savedResourcesPrefs(service).edit().clear().commit()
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
                val lateCallbackInvoked = AtomicBoolean(false)
                provider.onTileRequest(
                    42,
                    buildTileRequestData(tileId = 42, major = 1, minor = 200),
                    object : TileCallback.Stub() {
                        override fun updateTileData(tileData: TileData) {
                            lateCallbackInvoked.set(true)
                        }
                    }
                )
                shadowOf(Looper.getMainLooper()).idle()

                assertTrue(
                    "HTTP request should reach server while tileResponse is suspended",
                    requestReceived.await(5, TimeUnit.SECONDS)
                )

                // Tile removed -> clearSavedResources(42) -> unbind -> Service.onDestroy()
                val removeEvent =
                    EventBuilders.TileRemoveEvent
                        .Builder()
                        .setTileId(42)
                        .build()
                provider.onTileRemoveEvent(
                    TileRemoveEventData(
                        removeEvent.toProto().toByteArray(),
                        TileRemoveEventData.VERSION_PROTOBUF
                    )
                )
                shadowOf(Looper.getMainLooper()).idle()
                controller.destroy()
                shadowOf(Looper.getMainLooper()).idle()

                // Unblock server response to verify the cancelled coroutine does not resume.
                releaseServer.countDown()
                Thread.sleep(500)
                shadowOf(Looper.getMainLooper()).idle()

                val leakedKeys = savedResourcesPrefs(service).all.keys
                assertTrue(
                    "Orphaned tileResponse coroutine survived Service.onDestroy()! " +
                        "lateCallbackInvoked=${lateCallbackInvoked.get()}, " +
                        "re-populated saved_resources_shared_preferences keys=$leakedKeys",
                    !lateCallbackInvoked.get() && leakedKeys.isEmpty()
                )
            } finally {
                stopServer.set(true)
                releaseServer.countDown()
                server.close()
                serverThread.join(1_000)
            }
        }
    }
}

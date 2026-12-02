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
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.expression.VersionBuilders
import androidx.wear.protolayout.proto.ResourceProto
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.ResourcesCallback
import androidx.wear.tiles.ResourcesData
import androidx.wear.tiles.ResourcesRequestData
import androidx.wear.tiles.TileCallback
import androidx.wear.tiles.TileData
import androidx.wear.tiles.TileProvider
import androidx.wear.tiles.TileRequestData
import androidx.wear.tiles.TileService
import androidx.wear.tiles.proto.TileProto
import com.example.wear.tiles.messaging.AvatarSource
import com.example.wear.tiles.messaging.Contact
import com.example.wear.tiles.messaging.MessagingTileService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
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
class MessagingTileV1ResourcesTest {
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

    private fun buildResourcesRequestData(
        tileId: Int,
        version: String
    ): ResourcesRequestData {
        val request =
            RequestBuilders.ResourcesRequest
                .Builder()
                .setTileId(tileId)
                .setVersion(version)
                .build()
        return ResourcesRequestData(
            request.toProto().toByteArray(),
            ResourcesRequestData.VERSION_PROTOBUF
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

    private fun awaitResourcesData(
        provider: TileProvider,
        tileId: Int,
        version: String,
        timeoutMs: Long = 5_000L
    ): ResourcesData? {
        val received = AtomicReference<ResourcesData?>(null)
        val latch = CountDownLatch(1)
        provider.onResourcesRequest(
            tileId,
            buildResourcesRequestData(tileId, version),
            object : ResourcesCallback.Stub() {
                override fun updateResources(resourcesData: ResourcesData) {
                    received.set(resourcesData)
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

    private fun savedResourcesPrefs(context: Context) =
        context.getSharedPreferences("saved_resources_shared_preferences", Context.MODE_PRIVATE)

    @Test
    @Config(sdk = [30, 33, 34, 36])
    fun messagingTileService_v1Renderer_deliversRegisteredImagesAndCleansUpSavedPrefs() {
        val controller = Robolectric.buildService(MessagingTileService::class.java).create()
        val service = controller.get()
        setContactsField(
            service,
            listOf(
                Contact(0, "AC", "Ali C", AvatarSource.Resource(R.drawable.ali)),
                Contact(1, "JV", "Jyoti V", AvatarSource.None),
                Contact(2, "TB", "Taylor B", AvatarSource.Resource(R.drawable.taylor))
            )
        )
        savedResourcesPrefs(service).edit().clear().commit()

        val provider = bindTileProvider(service)
        val tileData = awaitTileData(provider, tileId = 1, major = 1, minor = 200)
        assertNotNull("Expected V1 TileData response", tileData)
        assertEquals(TileData.VERSION_PROTOBUF_1, tileData!!.version)

        val tileProto = TileProto.Tile.parseFrom(tileData.contents)
        assertTrue(
            "Expected non-empty resourcesVersion, got '${tileProto.resourcesVersion}'",
            tileProto.resourcesVersion.isNotEmpty()
        )

        val resData = awaitResourcesData(provider, tileId = 1, version = tileProto.resourcesVersion)
        assertNotNull("Expected V1 ResourcesData response", resData)
        val resMap =
            ResourceBuilders.Resources
                .fromProto(ResourceProto.Resources.parseFrom(resData!!.contents))
                .idToImageMapping

        assertEquals(
            "V1 onResourcesRequest should deliver all registered ProtoLayoutScope images",
            2,
            resMap.size
        )
        assertTrue(
            "saved_resources_shared_preferences should be empty after V1 resource consumption, " +
                "still contains: ${savedResourcesPrefs(service).all.keys}",
            savedResourcesPrefs(service).all.isEmpty()
        )
        controller.destroy()
    }

    @Test
    fun messagingTileService_noAvatars_omitsResourcesVersion() {
        val controller = Robolectric.buildService(MessagingTileService::class.java).create()
        val service = controller.get()
        setContactsField(
            service,
            listOf(
                Contact(1, "JV", "Jyoti V", AvatarSource.None),
                Contact(3, "FS", "Felipe S", AvatarSource.None)
            )
        )
        val provider = bindTileProvider(service)
        val tileData = awaitTileData(provider, tileId = 9, major = 1, minor = 200)
        assertNotNull(tileData)
        val tileProto = TileProto.Tile.parseFrom(tileData!!.contents)
        assertEquals("", tileProto.resourcesVersion)
        controller.destroy()
    }

    @Test
    fun messagingTileService_v2Renderer_deliversInlineImages() {
        val controller = Robolectric.buildService(MessagingTileService::class.java).create()
        val service = controller.get()
        setContactsField(
            service,
            listOf(
                Contact(0, "AC", "Ali C", AvatarSource.Resource(R.drawable.ali)),
                Contact(1, "JV", "Jyoti V", AvatarSource.None)
            )
        )
        val provider = bindTileProvider(service)
        val tileData = awaitTileData(provider, tileId = 2, major = 1, minor = 600)
        assertNotNull(tileData)
        assertEquals(TileData.VERSION_PROTOBUF_2, tileData!!.version)
        val tileProto = TileProto.Tile.parseFrom(tileData.contents)
        val inlineRes = ResourceBuilders.Resources.fromProto(tileProto.resources).idToImageMapping
        assertEquals(1, inlineRes.size)
        assertTrue(inlineRes.containsKey("contact:0"))
        controller.destroy()
    }
}

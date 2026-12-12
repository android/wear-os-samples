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
import com.example.wear.tiles.golden.AlarmTileService
import com.example.wear.tiles.golden.Calendar1TileService
import com.example.wear.tiles.golden.Calendar2TileService
import com.example.wear.tiles.golden.GoalTileService
import com.example.wear.tiles.golden.HikeTileService
import com.example.wear.tiles.golden.MediaTileService
import com.example.wear.tiles.golden.MindfulnessTileService
import com.example.wear.tiles.golden.NewsTileService
import com.example.wear.tiles.golden.SocialTileService2
import com.example.wear.tiles.golden.SocialTileService5
import com.example.wear.tiles.golden.SocialTileService6
import com.example.wear.tiles.golden.Timer1TileService
import com.example.wear.tiles.golden.Timer2TileService
import com.example.wear.tiles.golden.WeatherTileService
import com.example.wear.tiles.golden.WorkoutTileService1
import com.example.wear.tiles.golden.WorkoutTileService2
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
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
class GoldenTileV1ResourcesTest {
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

    private fun savedResourcesPrefs(context: Context) =
        context.getSharedPreferences("saved_resources_shared_preferences", Context.MODE_PRIVATE)

    @Test
    fun goldenTileServices_v1Renderer_deliverRegisteredImagesAndCleanUpSavedPrefs() {
        val services =
            listOf(
                AlarmTileService::class.java,
                Calendar1TileService::class.java,
                Calendar2TileService::class.java,
                GoalTileService::class.java,
                HikeTileService::class.java,
                MediaTileService::class.java,
                MindfulnessTileService::class.java,
                NewsTileService::class.java,
                SocialTileService2::class.java,
                SocialTileService5::class.java,
                SocialTileService6::class.java,
                Timer1TileService::class.java,
                Timer2TileService::class.java,
                WeatherTileService::class.java,
                WorkoutTileService1::class.java,
                WorkoutTileService2::class.java
            )

        val failures = mutableListOf<String>()
        services.forEachIndexed { idx, cls ->
            val tileId = 100 + idx
            val controller = Robolectric.buildService(cls).create()
            val service = controller.get()
            savedResourcesPrefs(service).edit().clear().commit()

            val provider = bindTileProvider(service)
            val tileData = awaitTileData(provider, tileId = tileId, major = 1, minor = 200)
            val tileProto = TileProto.Tile.parseFrom(tileData!!.contents)
            val resData = awaitResourcesData(provider, tileId = tileId, version = tileProto.resourcesVersion)
            val resMap =
                ResourceBuilders.Resources
                    .fromProto(
                        ResourceProto.Resources.parseFrom(resData!!.contents)
                    ).idToImageMapping
            val leakedKeys = savedResourcesPrefs(service).all.keys
            if (resMap.isEmpty() || leakedKeys.isNotEmpty()) {
                failures += "${cls.simpleName}(resVer='${tileProto.resourcesVersion}', " +
                    "images=${resMap.size}, leakedPrefKeys=$leakedKeys)"
            }
            controller.destroy()
        }

        assertTrue(
            "Golden TileServices dropped V1 resources or leaked saved prefs (${failures.size}/${services.size}):\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }
}

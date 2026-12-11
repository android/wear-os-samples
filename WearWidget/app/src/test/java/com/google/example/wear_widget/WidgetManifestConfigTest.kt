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
@file:Suppress("DEPRECATION")

package com.google.example.wear_widget

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Parcel
import androidx.glance.wear.core.WearWidgetProviderInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WidgetManifestConfigTest {

    @Test
    fun dualActionWidgetServices_declareTileSchema1600AndMatchingFqcnGroup() {
        val context: Application = ApplicationProvider.getApplicationContext()
        val pm = context.packageManager

        // Legacy Tile hosts (Tiles Renderer < 1.6) bind via BIND_TILE_PROVIDER without
        // WEAR_WIDGET_PROVIDER_SUPPORTED_IDENTIFIER and receive LegacyTileProviderImpl, which does
        // not handle onTileRequest. Schema metadata 1.600 prevents listing on those hosts.
        val service = Robolectric.buildService(HelloWidgetService::class.java).create().get()
        val legacyBinder = service.onBind(Intent("androidx.wear.tiles.action.BIND_TILE_PROVIDER"))
        assertNotNull(legacyBinder)
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        val handledOnTileRequest =
            try {
                data.writeInterfaceToken("androidx.wear.tiles.TileProvider")
                legacyBinder!!.transact(IBinder.FIRST_CALL_TRANSACTION + 1, data, reply, 0)
            } finally {
                data.recycle()
                reply.recycle()
            }
        assertFalse(handledOnTileRequest)

        val services =
            listOf(
                ComponentName(context, HelloWidgetService::class.java),
                ComponentName(context, WeatherWidgetService::class.java),
            )
        for (component in services) {
            val info = pm.getServiceInfo(component, PackageManager.GET_META_DATA)
            val meta = info.metaData
            assertNotNull("${component.shortClassName} missing meta-data", meta)
            assertEquals(1, meta.getInt("tiles_schema_major_version", -1))
            assertEquals(600, meta.getInt("tiles_schema_minor_version", -1))

            val providerInfo = WearWidgetProviderInfo.parseFromService(context, component)
            assertEquals(component.className, providerInfo.group)
        }
    }
}

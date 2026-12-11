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
package com.google.example.wear_widget

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Isolated Robolectric class so corrupting weather_prefs does not affect other test suites. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WeatherDataStoreCorruptionTest {

    @Test
    fun corruptDataStoreFile_recoversToDefaultStateWithoutCrashing() {
        val context: Application = ApplicationProvider.getApplicationContext()
        val dataStoreFile = File(context.filesDir, "datastore/weather_prefs.preferences_pb")
        dataStoreFile.parentFile!!.mkdirs()
        dataStoreFile.writeBytes(byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x7F))

        val state = runBlocking { context.getWeatherState() }
        assertEquals(WeatherState(72, WeatherCondition.SUNNY), state)
    }
}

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
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [PendingResultFinishShadow::class])
class WeatherUpdateReceiverTest {

    private fun appContext(): Application = ApplicationProvider.getApplicationContext()

    @Test
    fun fromInputOrNull_handlesEmojisWithAndWithoutVariationSelectorsQuotesAndNames() {
        // Without trailing U+FE0F variation selector
        assertEquals(WeatherCondition.SUNNY, WeatherCondition.fromInputOrNull("\u2600"))
        assertEquals(WeatherCondition.CLOUDY, WeatherCondition.fromInputOrNull("\u2601"))
        assertEquals(WeatherCondition.RAINY, WeatherCondition.fromInputOrNull("\uD83C\uDF27"))
        assertEquals(WeatherCondition.SNOWY, WeatherCondition.fromInputOrNull("\u2744"))

        // With U+FE0F and surrounding shell quotes/whitespace
        assertEquals(WeatherCondition.RAINY, WeatherCondition.fromInputOrNull(" '🌧️' "))
        assertEquals(WeatherCondition.SNOWY, WeatherCondition.fromInputOrNull("\"❄️\""))

        // Case-insensitive condition names
        assertEquals(WeatherCondition.CLOUDY, WeatherCondition.fromInputOrNull("cloudy"))
        assertEquals(WeatherCondition.RAINY, WeatherCondition.fromInputOrNull("RAINY"))

        // Unrecognized inputs
        assertNull(WeatherCondition.fromInputOrNull("foggy"))
        assertNull(WeatherCondition.fromInputOrNull(""))
    }

    @Test
    fun onReceive_parsesNonVs16RainEmojiAndLogsCanonicalCondition() {
        val context = appContext()
        runBlocking { context.setWeatherState(WeatherState(28, WeatherCondition.SNOWY)) }
        ShadowLog.clear()

        val completed =
            deliverBroadcastAndWait(
                context,
                Intent(WeatherUpdateReceiver.ACTION_UPDATE_WEATHER)
                    .putExtra(WeatherUpdateReceiver.EXTRA_TEMP, 48)
                    .putExtra(WeatherUpdateReceiver.EXTRA_CONDITION, "\uD83C\uDF27"),
            )
        assertTrue("goAsync().finish() did not complete", completed)

        assertEquals(
            WeatherState(48, WeatherCondition.RAINY),
            runBlocking { context.getWeatherState() },
        )

        val logs = ShadowLog.getLogsForTag("WeatherReceiver").map { it.msg }
        assertTrue(
            "Expected log with canonical RAINY state, got: $logs",
            logs.any { it.contains("48") && it.contains("RAINY") },
        )
    }

    @Test
    fun onReceive_preservesOmittedOrUnrecognizedFields() {
        val context = appContext()
        runBlocking { context.setWeatherState(WeatherState(28, WeatherCondition.SNOWY)) }
        ShadowLog.clear()

        // Temp-only broadcast preserves existing SNOWY condition
        assertTrue(
            deliverBroadcastAndWait(
                context,
                Intent(WeatherUpdateReceiver.ACTION_UPDATE_WEATHER)
                    .putExtra(WeatherUpdateReceiver.EXTRA_TEMP, 35),
            )
        )
        assertEquals(
            WeatherState(35, WeatherCondition.SNOWY),
            runBlocking { context.getWeatherState() },
        )

        // Unrecognized condition warns and preserves existing SNOWY condition
        assertTrue(
            deliverBroadcastAndWait(
                context,
                Intent(WeatherUpdateReceiver.ACTION_UPDATE_WEATHER)
                    .putExtra(WeatherUpdateReceiver.EXTRA_CONDITION, "tornado"),
            )
        )
        assertEquals(
            WeatherState(35, WeatherCondition.SNOWY),
            runBlocking { context.getWeatherState() },
        )
        assertTrue(
            ShadowLog.getLogsForTag("WeatherReceiver").any {
                it.msg.contains("Unrecognized condition extra")
            }
        )
    }

    private fun deliverBroadcastAndWait(context: Context, intent: Intent): Boolean {
        val latch = CountDownLatch(1)
        PendingResultFinishShadow.onFinish = { latch.countDown() }
        try {
            val receiver = WeatherUpdateReceiver()
            PendingResultFinishShadow.attachPendingResult(receiver)
            receiver.onReceive(context, intent)
            return latch.await(5, TimeUnit.SECONDS)
        } finally {
            PendingResultFinishShadow.onFinish = null
        }
    }
}

@Implements(BroadcastReceiver.PendingResult::class)
class PendingResultFinishShadow {
    @Implementation
    fun finish() {
        onFinish?.invoke()
    }

    companion object {
        @Volatile var onFinish: (() -> Unit)? = null

        fun attachPendingResult(receiver: BroadcastReceiver) {
            val prCtor =
                BroadcastReceiver.PendingResult::class
                    .java
                    .declaredConstructors
                    .first { it.parameterTypes.size >= 5 }
                    .apply { isAccessible = true }
            val args: Array<Any?> =
                prCtor.parameterTypes
                    .mapIndexed { idx, t ->
                        when {
                            idx == 3 && t == Int::class.javaPrimitiveType -> 2
                            t == Int::class.javaPrimitiveType -> 0
                            t == Boolean::class.javaPrimitiveType -> false
                            else -> null
                        }
                    }
                    .toTypedArray()
            val pr = prCtor.newInstance(*args) as BroadcastReceiver.PendingResult
            BroadcastReceiver::class
                .java
                .getDeclaredField("mPendingResult")
                .apply { isAccessible = true }
                .set(receiver, pr)
        }
    }
}

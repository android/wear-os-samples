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
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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

    @Test
    fun onReceive_ignoresNonIntegerTempExtraAndAcceptsZeroAndOne() {
        val context = appContext()
        runBlocking { context.setWeatherState(WeatherState(28, WeatherCondition.SNOWY)) }
        ShadowLog.clear()

        // Non-integer temp extra must warn and preserve existing temperature (not reset to 72).
        assertTrue(
            deliverBroadcastAndWait(
                context,
                Intent(WeatherUpdateReceiver.ACTION_UPDATE_WEATHER)
                    .putExtra(WeatherUpdateReceiver.EXTRA_TEMP, "50"),
            )
        )
        assertEquals(
            WeatherState(28, WeatherCondition.SNOWY),
            runBlocking { context.getWeatherState() },
        )
        assertTrue(
            ShadowLog.getLogsForTag("WeatherReceiver").any {
                it.msg.contains("Ignoring non-integer 'temp' extra")
            }
        )

        // Sentinel boundary integers 0 and 1 must still be accepted cleanly.
        assertTrue(
            deliverBroadcastAndWait(
                context,
                Intent(WeatherUpdateReceiver.ACTION_UPDATE_WEATHER)
                    .putExtra(WeatherUpdateReceiver.EXTRA_TEMP, 0),
            )
        )
        assertEquals(
            WeatherState(0, WeatherCondition.SNOWY),
            runBlocking { context.getWeatherState() },
        )

        assertTrue(
            deliverBroadcastAndWait(
                context,
                Intent(WeatherUpdateReceiver.ACTION_UPDATE_WEATHER)
                    .putExtra(WeatherUpdateReceiver.EXTRA_TEMP, 1),
            )
        )
        assertEquals(
            WeatherState(1, WeatherCondition.SNOWY),
            runBlocking { context.getWeatherState() },
        )
    }

    @Test
    fun updateWeatherState_concurrentPartialUpdatesPreserveBothFields() {
        val context = appContext()
        repeat(25) { idx ->
            runBlocking {
                context.setWeatherState(WeatherState(72, WeatherCondition.SUNNY))
                val tempJob = async(Dispatchers.IO) { context.updateWeatherState(temp = 30 + idx) }
                val condJob =
                    async(Dispatchers.IO) {
                        context.updateWeatherState(condition = WeatherCondition.SNOWY)
                    }
                tempJob.await()
                condJob.await()
                assertEquals(
                    WeatherState(30 + idx, WeatherCondition.SNOWY),
                    context.getWeatherState(),
                )
            }
        }
    }

    @Test
    fun enqueueWeatherUpdate_catchesPushErrorsAndTimeoutsWithoutBreakingScope() {
        val context = appContext()
        val originalTrigger = triggerWeatherWidgetUpdate
        ShadowLog.clear()
        try {
            // 1. RuntimeException from host push IPC is logged and does not crash or kill scope.
            triggerWeatherWidgetUpdate = { throw RuntimeException("Simulated host push error") }
            runBlocking {
                enqueueWeatherUpdate(context, temp = 55, condition = WeatherCondition.CLOUDY).join()
            }
            assertEquals(
                WeatherState(55, WeatherCondition.CLOUDY),
                runBlocking { context.getWeatherState() },
            )
            assertTrue(
                ShadowLog.getLogsForTag("WeatherUpdate").any {
                    it.msg.contains("Error updating weather")
                }
            )

            // 2. TimeoutCancellationException is caught before CancellationException.
            triggerWeatherWidgetUpdate = { withTimeout(1L) { delay(1_000L) } }
            runBlocking {
                enqueueWeatherUpdate(context, temp = 48, condition = WeatherCondition.RAINY).join()
            }
            assertEquals(
                WeatherState(48, WeatherCondition.RAINY),
                runBlocking { context.getWeatherState() },
            )
            assertTrue(
                ShadowLog.getLogsForTag("WeatherUpdate").any {
                    it.msg.contains("Timed out pushing weather widget update")
                }
            )

            // 3. Shared scope stays healthy for subsequent updates.
            var pushCount = 0
            triggerWeatherWidgetUpdate = { pushCount++ }
            runBlocking {
                enqueueWeatherUpdate(context, temp = 28, condition = WeatherCondition.SNOWY).join()
            }
            assertEquals(1, pushCount)
            assertEquals(
                WeatherState(28, WeatherCondition.SNOWY),
                runBlocking { context.getWeatherState() },
            )
        } finally {
            triggerWeatherWidgetUpdate = originalTrigger
        }
    }

    @Test
    fun toWeatherStateFlow_recoversOnIoExceptionAndRethrowsNonIoErrors() {
        ShadowLog.clear()

        val recovered = runBlocking {
            flow<Preferences> { throw IOException("Simulated read error") }
                .toWeatherStateFlow()
                .first()
        }
        assertEquals(WeatherState(72, WeatherCondition.SUNNY), recovered)
        assertTrue(
            ShadowLog.getLogsForTag("WeatherUpdate").any {
                it.msg.contains("Error reading weather preferences")
            }
        )

        try {
            runBlocking {
                flow<Preferences> { throw IllegalStateException("Unexpected error") }
                    .toWeatherStateFlow()
                    .first()
            }
            fail("Expected non-IOException to be rethrown")
        } catch (expected: IllegalStateException) {
            assertEquals("Unexpected error", expected.message)
        }
    }

    @Test
    fun enqueueWeatherUpdate_serializesRapidSequentialUpdatesInFifoOrder() {
        val context = appContext()
        val originalTrigger = triggerWeatherWidgetUpdate
        val firstPushStarted = CountDownLatch(1)
        val allowFirstPushFinish = CompletableDeferred<Unit>()
        val inFlight = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val pushedStates = CopyOnWriteArrayList<WeatherState>()

        triggerWeatherWidgetUpdate = { appCtx ->
            val current = inFlight.incrementAndGet()
            maxConcurrent.accumulateAndGet(current, Math::max)
            try {
                val state = appCtx.getWeatherState()
                if (pushedStates.isEmpty()) {
                    firstPushStarted.countDown()
                    allowFirstPushFinish.await()
                }
                pushedStates.add(state)
            } finally {
                inFlight.decrementAndGet()
            }
        }

        try {
            val job1 = enqueueWeatherUpdate(context, temp = 55, condition = WeatherCondition.CLOUDY)
            assertTrue(firstPushStarted.await(5, TimeUnit.SECONDS))

            // Fire two more taps rapidly while the first push is still in flight.
            val job2 = enqueueWeatherUpdate(context, temp = 48, condition = WeatherCondition.RAINY)
            val job3 = enqueueWeatherUpdate(context, temp = 28, condition = WeatherCondition.SNOWY)

            allowFirstPushFinish.complete(Unit)
            runBlocking {
                job1.join()
                job2.join()
                job3.join()
            }

            assertEquals(1, maxConcurrent.get())
            assertEquals(
                listOf(
                    WeatherState(55, WeatherCondition.CLOUDY),
                    WeatherState(48, WeatherCondition.RAINY),
                    WeatherState(28, WeatherCondition.SNOWY),
                ),
                pushedStates,
            )
            assertEquals(
                WeatherState(28, WeatherCondition.SNOWY),
                runBlocking { context.getWeatherState() },
            )
        } finally {
            allowFirstPushFinish.complete(Unit)
            triggerWeatherWidgetUpdate = originalTrigger
        }
    }

    @Test
    fun enqueueWeatherUpdate_catchesStorageWriteIoExceptionWithoutPushingWidget() {
        val context = appContext()
        val originalPersist = persistWeatherState
        val originalTrigger = triggerWeatherWidgetUpdate
        var pushCount = 0
        ShadowLog.clear()
        try {
            persistWeatherState = { _, _, _ -> throw IOException("Simulated disk full") }
            triggerWeatherWidgetUpdate = { pushCount++ }

            runBlocking {
                enqueueWeatherUpdate(context, temp = 55, condition = WeatherCondition.CLOUDY).join()
            }
            assertEquals(0, pushCount)
            assertTrue(
                ShadowLog.getLogsForTag("WeatherUpdate").any {
                    it.msg.contains("Error updating weather")
                }
            )

            // Scope and mutex remain healthy after a write failure.
            persistWeatherState = originalPersist
            runBlocking {
                enqueueWeatherUpdate(context, temp = 28, condition = WeatherCondition.SNOWY).join()
            }
            assertEquals(1, pushCount)
            assertEquals(
                WeatherState(28, WeatherCondition.SNOWY),
                runBlocking { context.getWeatherState() },
            )
        } finally {
            persistWeatherState = originalPersist
            triggerWeatherWidgetUpdate = originalTrigger
        }
    }

    @Test
    fun persistAndTriggerWeatherUpdate_rethrowsNonTimeoutCancellationAndReleasesMutex() {
        val context = appContext()
        val originalTrigger = triggerWeatherWidgetUpdate
        val enteredTrigger = CountDownLatch(1)
        var caughtCancellation = false
        try {
            triggerWeatherWidgetUpdate = {
                enteredTrigger.countDown()
                delay(10_000L)
            }

            runBlocking {
                val job =
                    launch(Dispatchers.IO) {
                        try {
                            context.persistAndTriggerWeatherUpdate(
                                temp = 55,
                                condition = WeatherCondition.CLOUDY,
                            )
                        } catch (e: CancellationException) {
                            caughtCancellation = true
                            throw e
                        }
                    }
                assertTrue(enteredTrigger.await(5, TimeUnit.SECONDS))
                job.cancel()
                job.join()
                assertTrue(
                    "Expected non-timeout CancellationException to propagate",
                    caughtCancellation,
                )
            }

            // Mutex must be unlocked after cancellation so subsequent updates succeed.
            var pushCount = 0
            triggerWeatherWidgetUpdate = { pushCount++ }
            runBlocking {
                enqueueWeatherUpdate(context, temp = 28, condition = WeatherCondition.SNOWY).join()
            }
            assertEquals(1, pushCount)
        } finally {
            triggerWeatherWidgetUpdate = originalTrigger
        }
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

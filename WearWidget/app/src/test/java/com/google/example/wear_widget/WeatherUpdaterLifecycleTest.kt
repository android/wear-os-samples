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
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.provider.Settings
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.glance.wear.GlanceWearWidget
import androidx.glance.wear.core.ContainerInfo
import androidx.glance.wear.core.WearWidgetParams
import androidx.glance.wear.core.WidgetInstanceId
import androidx.glance.wear.parcel.IExecutionCallback
import androidx.glance.wear.parcel.IWearWidgetCallback
import androidx.glance.wear.parcel.IWearWidgetProvider
import androidx.glance.wear.parcel.IWearWidgetUpdateRequester
import androidx.glance.wear.parcel.WearWidgetRawContentParcel
import androidx.glance.wear.parcel.WearWidgetUpdateRequestParcel
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowBuild
import org.robolectric.shadows.ShadowLooper

/**
 * Verifies [WeatherUpdater], [WeatherActivity], and [WeatherUpdateReceiver] against the Wear OS 7+
 * (API 37+) non-developer-mode push update path:
 * - Immediate Activity dismissal does not cancel persistence or widget push.
 * - Host push errors do not crash the Activity.
 * - Rapid overlapping taps and broadcasts serialize and conflate to the latest state.
 * - [WeatherUpdateReceiver] finishes `goAsync()` safely inside Android's 10s broadcast ANR limit
 *   when the widget host stalls.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(
    sdk = [33],
    qualifiers = "w227dp-h227dp-small-notlong-round-watch-xhdpi-keyshidden-nonav",
    shadows = [TrackingPendingResultShadow::class],
)
class WeatherUpdaterLifecycleTest {

    @get:Rule val composeRule = createEmptyComposeRule()

    private fun appContext(): Application = ApplicationProvider.getApplicationContext()

    private fun setForceApi37(value: Boolean?) {
        val field =
            GlanceWearWidget::class.java.getDeclaredField("forceIsAtLeast37ForTesting").apply {
                isAccessible = true
            }
        field.set(null, value)
    }

    @After
    fun tearDown() {
        setForceApi37(null)
        ShadowBuild.reset()
        TrackingPendingResultShadow.onFinish = null
    }

    /**
     * Configures the production API 37+ push path (Developer Options off, non-emulator hardware,
     * warm WearWidgetCache populated through [WeatherWidgetService.onWidgetRequest], and a fake
     * host [IWearWidgetUpdateRequester] registered via Robolectric).
     */
    private fun configureApi37PushHost(
        context: Application,
        requester: IWearWidgetUpdateRequester.Stub,
    ) {
        setForceApi37(true)
        ShadowBuild.setHardware("pixel")
        Settings.Global.putInt(
            context.contentResolver,
            Settings.Global.DEVELOPMENT_SETTINGS_ENABLED,
            0,
        )

        val hostComponent = ComponentName("com.google.android.wearable.app", "FakeWidgetUpdateHost")
        val shadowPm = Shadows.shadowOf(context.packageManager)
        shadowPm.addServiceIfNotPresent(hostComponent).apply { exported = true }
        shadowPm.addIntentFilterForService(
            hostComponent,
            IntentFilter("androidx.glance.wear.action.BIND_UPDATE_REQUESTER"),
        )
        Shadows.shadowOf(context).setComponentNameAndServiceForBindService(hostComponent, requester)

        val widgetService =
            Robolectric.buildService(WeatherWidgetService::class.java).create().get()
        val bindNative =
            Intent("androidx.glance.wear.action.BIND_WIDGET_PROVIDER").apply {
                identifier = "androidx.glance.wear.WEAR_WIDGET_PROVIDER_SUPPORTED"
            }
        val provider = IWearWidgetProvider.Stub.asInterface(widgetService.onBind(bindNative))
        val warmLatch = CountDownLatch(1)
        val params =
            WearWidgetParams(
                instanceId = WidgetInstanceId("tiles", 42),
                containerType = ContainerInfo.CONTAINER_TYPE_SMALL,
                widthDp = 182f,
                heightDp = 76f,
                horizontalPaddingDp = 0f,
                verticalPaddingDp = 0f,
                cornerRadiusDp = 26f,
            )
        provider.onWidgetRequest(
            params.toParcel(),
            object : IWearWidgetCallback.Stub() {
                override fun updateWidgetContent(contentParcel: WearWidgetRawContentParcel?) {
                    warmLatch.countDown()
                }

                override fun getInterfaceVersion(): Int = VERSION
            },
        )
        pumpMainLooperUntil(timeoutMs = 5_000L) { warmLatch.count == 0L }
        assertEquals("Failed to warm WearWidgetCache via WeatherWidgetService", 0L, warmLatch.count)
    }

    private fun pumpMainLooperUntil(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(25)
        }
    }

    @Test
    fun dismissingWeatherActivityRightAfterTap_stillPersistsAndPushesWidgetUpdate() {
        val context = appContext()
        runBlocking { context.setWeatherState(WeatherState(72, WeatherCondition.SUNNY)) }

        val pushReceived = CountDownLatch(1)
        val pushCompleted = CountDownLatch(1)
        val releasePush = CountDownLatch(1)

        val hostRequester =
            object : IWearWidgetUpdateRequester.Stub() {
                override fun getApiVersion(): Int = 1

                override fun requestUpdate(
                    requestParcel: WearWidgetUpdateRequestParcel?,
                    contentParcel: WearWidgetRawContentParcel?,
                    callback: IExecutionCallback?,
                ) {
                    pushReceived.countDown()
                    Thread {
                            releasePush.await(2, TimeUnit.SECONDS)
                            callback?.onSuccess()
                            pushCompleted.countDown()
                        }
                        .start()
                }

                override fun getInterfaceVersion(): Int = VERSION
            }
        configureApi37PushHost(context, hostRequester)

        ActivityScenario.launch(WeatherActivity::class.java).use { scenario ->
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Cloudy").performClick()
            scenario.moveToState(Lifecycle.State.DESTROYED)
        }

        releasePush.countDown()
        pumpMainLooperUntil(timeoutMs = 5_000L) { pushCompleted.count == 0L }

        assertEquals(
            "WeatherState should be saved as CLOUDY even after immediate Activity dismissal",
            WeatherState(55, WeatherCondition.CLOUDY),
            runBlocking { context.getWeatherState() },
        )
        assertEquals(
            "Widget push should still reach host after Activity leaves composition",
            0L,
            pushReceived.count,
        )
    }

    @Test
    fun hostPushError_doesNotCrashWeatherActivity() {
        val context = appContext()
        runBlocking { context.setWeatherState(WeatherState(72, WeatherCondition.SUNNY)) }

        val errorDelivered = CountDownLatch(1)
        val hostRequester =
            object : IWearWidgetUpdateRequester.Stub() {
                override fun getApiVersion(): Int = 1

                override fun requestUpdate(
                    requestParcel: WearWidgetUpdateRequestParcel?,
                    contentParcel: WearWidgetRawContentParcel?,
                    callback: IExecutionCallback?,
                ) {
                    callback?.onError(1, "Simulated SysUI UPDATE_ERROR_CODE_INTERNAL_ERROR")
                    errorDelivered.countDown()
                }

                override fun getInterfaceVersion(): Int = VERSION
            }
        configureApi37PushHost(context, hostRequester)

        val uncaught = AtomicReference<Throwable?>(null)
        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught.set(e) }
        try {
            ActivityScenario.launch(WeatherActivity::class.java).use {
                composeRule.waitForIdle()
                composeRule.onNodeWithText("Cloudy").performClick()

                pumpMainLooperUntil(timeoutMs = 5_000L) { errorDelivered.count == 0L }
                Thread.sleep(150)
                ShadowLooper.idleMainLooper()
            }
        } catch (t: Throwable) {
            uncaught.compareAndSet(null, t)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(prevHandler)
        }

        assertEquals("Host error should have been delivered", 0L, errorDelivered.count)
        assertTrue(
            "WeatherActivity crashed with uncaught exception on host push error: ${uncaught.get()}",
            uncaught.get() == null,
        )
    }

    @Test
    fun rapidTapsAndBroadcast_serializeAndConflatePushesToLatestState() {
        val context = appContext()
        runBlocking { context.setWeatherState(WeatherState(72, WeatherCondition.SUNNY)) }

        val inFlight = AtomicInteger(0)
        val maxConcurrentPushes = AtomicInteger(0)
        val firstPushStarted = CountDownLatch(1)
        val releaseFirstPush = CountDownLatch(1)
        val pushCount = AtomicInteger(0)
        val pushOrder = CopyOnWriteArrayList<Int>()

        val hostRequester =
            object : IWearWidgetUpdateRequester.Stub() {
                override fun getApiVersion(): Int = 1

                override fun requestUpdate(
                    requestParcel: WearWidgetUpdateRequestParcel?,
                    contentParcel: WearWidgetRawContentParcel?,
                    callback: IExecutionCallback?,
                ) {
                    val seq = pushCount.incrementAndGet()
                    val current = inFlight.incrementAndGet()
                    maxConcurrentPushes.accumulateAndGet(current, ::maxOf)
                    if (seq == 1) {
                        firstPushStarted.countDown()
                        Thread {
                                releaseFirstPush.await(2, TimeUnit.SECONDS)
                                pushOrder.add(1)
                                inFlight.decrementAndGet()
                                callback?.onSuccess()
                            }
                            .start()
                    } else {
                        pushOrder.add(seq)
                        inFlight.decrementAndGet()
                        callback?.onSuccess()
                        releaseFirstPush.countDown()
                    }
                }

                override fun getInterfaceVersion(): Int = VERSION
            }
        configureApi37PushHost(context, hostRequester)

        ActivityScenario.launch(WeatherActivity::class.java).use {
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Cloudy").performClick()

            pumpMainLooperUntil(timeoutMs = 5_000L) { firstPushStarted.count == 0L }
            assertEquals("Push #1 never reached host", 0L, firstPushStarted.count)

            // Queue two overlapping updates while push #1 is in flight: a broadcast (Rainy)
            // followed immediately by a UI tap (Sunny). DataStore should persist Sunny immediately,
            // and both updates should conflate into a single follow-up push (#2).
            val receiver = WeatherUpdateReceiver()
            TrackingPendingResultShadow.attachPendingResult(receiver)
            receiver.onReceive(
                context,
                Intent(WeatherUpdateReceiver.ACTION_UPDATE_WEATHER)
                    .putExtra(WeatherUpdateReceiver.EXTRA_TEMP, 48)
                    .putExtra(WeatherUpdateReceiver.EXTRA_CONDITION, WeatherCondition.RAINY.emoji),
            )
            pumpMainLooperUntil(timeoutMs = 2_000L) {
                runBlocking { context.getWeatherState() } ==
                    WeatherState(48, WeatherCondition.RAINY)
            }
            composeRule.onNodeWithText("Sunny").performClick()
            pumpMainLooperUntil(timeoutMs = 2_000L) {
                runBlocking { context.getWeatherState() } ==
                    WeatherState(72, WeatherCondition.SUNNY)
            }

            // While push #1 is held, no concurrent push #2 may start.
            Thread.sleep(150)
            ShadowLooper.idleMainLooper()
            assertEquals("Concurrent push started while push #1 was in flight", 1, pushCount.get())

            // Release push #1 so the conflated follow-up push (#2) executes.
            releaseFirstPush.countDown()
            pumpMainLooperUntil(timeoutMs = 5_000L) { pushOrder.size >= 2 }
            Thread.sleep(150)
            ShadowLooper.idleMainLooper()
        }

        assertEquals(
            "Overlapping pushes ran concurrently (maxConcurrent=${maxConcurrentPushes.get()})",
            1,
            maxConcurrentPushes.get(),
        )
        assertEquals(
            "Expected push #1 followed by a single conflated push #2, got order=$pushOrder",
            listOf(1, 2),
            pushOrder.toList(),
        )
        assertEquals(
            WeatherState(72, WeatherCondition.SUNNY),
            runBlocking { context.getWeatherState() },
        )
    }

    @Test
    fun weatherUpdateReceiver_boundsGoAsyncWhenPushHostStalls() {
        val context = appContext()
        runBlocking { context.setWeatherState(WeatherState(72, WeatherCondition.SUNNY)) }

        val pushStarted = CountDownLatch(1)
        val stalledCallback = AtomicReference<IExecutionCallback?>(null)
        val stallingRequester =
            object : IWearWidgetUpdateRequester.Stub() {
                override fun getApiVersion(): Int = 1

                override fun requestUpdate(
                    requestParcel: WearWidgetUpdateRequestParcel?,
                    contentParcel: WearWidgetRawContentParcel?,
                    callback: IExecutionCallback?,
                ) {
                    // Simulate a hung/restarting host that never responds within the ANR window.
                    stalledCallback.set(callback)
                    pushStarted.countDown()
                }

                override fun getInterfaceVersion(): Int = VERSION
            }
        configureApi37PushHost(context, stallingRequester)

        val finishLatch = CountDownLatch(1)
        TrackingPendingResultShadow.onFinish = { finishLatch.countDown() }
        val receiver = WeatherUpdateReceiver()
        TrackingPendingResultShadow.attachPendingResult(receiver)

        val startMs = System.currentTimeMillis()
        try {
            receiver.onReceive(
                context,
                Intent(WeatherUpdateReceiver.ACTION_UPDATE_WEATHER)
                    .putExtra(WeatherUpdateReceiver.EXTRA_TEMP, 55)
                    .putExtra(WeatherUpdateReceiver.EXTRA_CONDITION, WeatherCondition.CLOUDY.emoji),
            )

            // Must finish strictly under Android's 10s foreground BroadcastReceiver ANR threshold.
            pumpMainLooperUntil(timeoutMs = 8_500L) { finishLatch.count == 0L }
        } finally {
            // Release the stalled binder callback so the background push worker returns to idle.
            stalledCallback.getAndSet(null)?.onSuccess()
            Thread.sleep(100)
            ShadowLooper.idleMainLooper()
        }
        val elapsedMs = System.currentTimeMillis() - startMs

        assertEquals("Push request should have reached stalling host", 0L, pushStarted.count)
        assertEquals(
            "WeatherUpdateReceiver held goAsync() for ${elapsedMs}ms without finishing " +
                "(exceeding safe <8.5s broadcast budget against Android's 10s ANR limit)",
            0L,
            finishLatch.count,
        )
    }
}

@Implements(BroadcastReceiver.PendingResult::class)
class TrackingPendingResultShadow {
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
                    .toTypedArray<Any?>()
            val pr = prCtor.newInstance(*args) as BroadcastReceiver.PendingResult
            BroadcastReceiver::class
                .java
                .getDeclaredField("mPendingResult")
                .apply { isAccessible = true }
                .set(receiver, pr)
        }
    }
}

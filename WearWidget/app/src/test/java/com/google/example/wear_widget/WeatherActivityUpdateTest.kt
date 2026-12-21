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
import android.content.Context
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w227dp-h227dp-small-notlong-round-watch-xhdpi-keyshidden-nonav")
class WeatherActivityUpdateTest {

    @get:Rule val composeRule = createEmptyComposeRule()

    @Test
    fun weatherActivity_immediateDismissAfterTapStillPersistsAndPushesWidget() {
        val app: Application = ApplicationProvider.getApplicationContext()
        runBlocking { app.setWeatherState(WeatherState(72, WeatherCondition.SUNNY)) }

        val originalTrigger = triggerWeatherWidgetUpdate
        val pushStarted = CountDownLatch(1)
        val allowPushFinish = CompletableDeferred<Unit>()
        val pushFinished = CountDownLatch(1)
        val receivedContext = AtomicReference<Context?>()

        triggerWeatherWidgetUpdate = { ctx ->
            receivedContext.set(ctx)
            pushStarted.countDown()
            allowPushFinish.await()
            pushFinished.countDown()
        }

        try {
            val scenario = ActivityScenario.launch(WeatherActivity::class.java)
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Cloudy").performClick()

            assertTrue(
                "Widget push should start after tapping Cloudy",
                pushStarted.await(5, TimeUnit.SECONDS),
            )

            // Destroy the Activity while widget push is still in-flight (simulating
            // swipe-to-dismiss).
            scenario.moveToState(Lifecycle.State.DESTROYED)
            scenario.close()

            allowPushFinish.complete(Unit)
            assertTrue(
                "Widget push must survive Activity destruction",
                pushFinished.await(5, TimeUnit.SECONDS),
            )
            assertEquals(app, receivedContext.get())
            assertEquals(
                WeatherState(55, WeatherCondition.CLOUDY),
                runBlocking { app.getWeatherState() },
            )
        } finally {
            allowPushFinish.complete(Unit)
            triggerWeatherWidgetUpdate = originalTrigger
        }
    }
}

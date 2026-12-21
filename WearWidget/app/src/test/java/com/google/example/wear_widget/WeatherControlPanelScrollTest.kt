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

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.MaterialTheme
import kotlin.math.ceil
import kotlin.math.floor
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
class WeatherControlPanelScrollTest {

    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun subtitle_scalesAndFadesWhenScrolledIntoTopTransformationZone() {
        composeRule.setContent {
            MaterialTheme {
                AppScaffold {
                    WeatherControlPanel(
                        currentState = WeatherState(72, WeatherCondition.SUNNY),
                        onUpdate = { _, _ -> },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val initialBounds =
            requireNotNull(findSubtitleBounds()) { "Subtitle not found at initial composition" }
        val initialStats = measureSubtitleInk(initialBounds)
        assertTrue(
            "Expected visible subtitle pixels at rest, got $initialStats (bounds=$initialBounds)",
            initialStats.peakLuma > 100 && initialStats.inkWidth > 80,
        )

        // Drag upward in small zero-fling increments until the subtitle sits inside the top
        // transformation zone (below TimeText and still composed).
        var edgeStats: InkStats? = null
        var lastBounds = initialBounds
        for (step in 0 until 15) {
            composeRule.onRoot().performTouchInput {
                down(center)
                // Cross touch slop cleanly, then hold briefly before releasing so velocity is 0.
                moveBy(Offset(0f, -24f), delayMillis = 16L)
                moveBy(Offset(0f, -18f), delayMillis = 16L)
                advanceEventTime(200L)
                up()
            }
            composeRule.waitForIdle()
            val bounds = findSubtitleBounds() ?: break
            lastBounds = bounds
            if (bounds.top in 4f..90f && bounds.bottom > bounds.top + 8f) {
                val stats = measureSubtitleInk(bounds)
                if (stats.inkWidth > 0) {
                    edgeStats = stats
                }
            }
            if (bounds.top < 16f) break
        }

        val transformed =
            requireNotNull(edgeStats) {
                "Subtitle never entered the top transformation zone " +
                    "(initial=$initialStats, initialBounds=$initialBounds, lastBounds=$lastBounds)"
            }
        assertTrue(
            "Expected subtitle width to scale down near top edge: initial=$initialStats edge=$transformed",
            transformed.inkWidth < (initialStats.inkWidth * 0.92f),
        )
        assertTrue(
            "Expected subtitle brightness to fade via container + content alpha near top edge: initial=$initialStats edge=$transformed",
            transformed.peakLuma < (initialStats.peakLuma * 0.70f),
        )
    }

    private data class InkStats(val inkWidth: Int, val peakLuma: Int)

    private fun findSubtitleBounds(): Rect? =
        composeRule
            .onAllNodesWithText("Simulate weather sync")
            .fetchSemanticsNodes()
            .firstOrNull()
            ?.boundsInRoot

    private fun measureSubtitleInk(bounds: Rect): InkStats {
        lateinit var fullBitmap: Bitmap
        composeRule.runOnIdle {
            val rootView = composeRule.activity.window.decorView
            fullBitmap =
                Bitmap.createBitmap(rootView.width, rootView.height, Bitmap.Config.ARGB_8888)
            rootView.draw(Canvas(fullBitmap))
        }
        val left = floor(bounds.left).toInt().coerceIn(0, fullBitmap.width - 1)
        val top = floor(bounds.top).toInt().coerceIn(0, fullBitmap.height - 1)
        val right = ceil(bounds.right).toInt().coerceIn(left + 1, fullBitmap.width)
        val bottom = ceil(bounds.bottom).toInt().coerceIn(top + 1, fullBitmap.height)

        var minX = right
        var maxX = left - 1
        var peakLuma = 0
        for (y in top until bottom) {
            for (x in left until right) {
                val pixel = fullBitmap.getPixel(x, y)
                val alpha = Color.alpha(pixel)
                val luma =
                    ((Color.red(pixel) * 299 + Color.green(pixel) * 587 + Color.blue(pixel) * 114) /
                        1000) * alpha / 255
                if (luma > peakLuma) peakLuma = luma
                if (luma > 12) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                }
            }
        }
        val inkWidth = if (maxX >= minX) maxX - minX + 1 else 0
        return InkStats(inkWidth = inkWidth, peakLuma = peakLuma)
    }
}

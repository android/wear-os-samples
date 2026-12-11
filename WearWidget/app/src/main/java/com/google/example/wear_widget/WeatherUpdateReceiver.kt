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

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

// This BroadcastReceiver is used to simulate external updates for the sample.
class WeatherUpdateReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "WeatherReceiver"
        const val ACTION_UPDATE_WEATHER = "com.google.example.wear_widget.UPDATE_WEATHER"
        const val EXTRA_TEMP = "temp"
        const val EXTRA_CONDITION = "condition"
        private val BROADCAST_TIMEOUT = 7.seconds

        private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_UPDATE_WEATHER) {
            val temp = intent.getIntExtra(EXTRA_TEMP, 72)
            val condition = intent.getStringExtra(EXTRA_CONDITION) ?: "☀️"
            val state = WeatherState(temp, WeatherCondition.fromEmoji(condition))

            val appContext = context.applicationContext
            val pendingResult = goAsync()
            // To keep this sample free of extra dependencies, bound goAsync() well under
            // Android's 10-second foreground BroadcastReceiver ANR limit (triggerUpdateAll's
            // internal push IPC timeout is 10 seconds). Production apps performing background
            // widget updates should schedule a WorkManager CoroutineWorker instead of holding
            // goAsync().
            scope.launch {
                try {
                    val targetGeneration = WeatherUpdater.enqueueUpdate(appContext, state)
                    val completed =
                        withTimeoutOrNull(BROADCAST_TIMEOUT) {
                            WeatherUpdater.awaitPush(targetGeneration)
                        }
                    if (completed == null) {
                        Log.w(
                            TAG,
                            "Timed out waiting for widget push within broadcast window; " +
                                "finishing goAsync() to avoid ANR",
                        )
                    } else {
                        Log.d(TAG, "Pushed weather update: $temp, $condition")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error updating weather", e)
                } finally {
                    pendingResult.finish()
                }
            }
        }
    }
}

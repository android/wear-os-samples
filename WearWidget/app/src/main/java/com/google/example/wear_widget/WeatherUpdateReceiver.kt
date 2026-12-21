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

// This BroadcastReceiver is used to simulate external updates for the sample.
class WeatherUpdateReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "WeatherReceiver"
        const val ACTION_UPDATE_WEATHER = "com.google.example.wear_widget.UPDATE_WEATHER"
        const val EXTRA_TEMP = "temp"
        const val EXTRA_CONDITION = "condition"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_UPDATE_WEATHER) {
            val tempExtra =
                if (intent.hasExtra(EXTRA_TEMP)) {
                    val sentinel0 = intent.getIntExtra(EXTRA_TEMP, 0)
                    val sentinel1 = intent.getIntExtra(EXTRA_TEMP, 1)
                    if (sentinel0 == sentinel1) {
                        sentinel0
                    } else {
                        Log.w(
                            TAG,
                            "Ignoring non-integer '$EXTRA_TEMP' extra; keeping existing temperature",
                        )
                        null
                    }
                } else {
                    null
                }
            val rawCondition = intent.getStringExtra(EXTRA_CONDITION)
            val parsedCondition =
                if (rawCondition != null) {
                    WeatherCondition.fromInputOrNull(rawCondition).also { parsed ->
                        if (parsed == null) {
                            Log.w(
                                TAG,
                                "Unrecognized condition extra '$rawCondition'; keeping existing condition",
                            )
                        }
                    }
                } else {
                    null
                }

            val goAsync = goAsync()
            // In production apps, schedule a WorkManager CoroutineWorker for background widget
            // updates instead of holding goAsync() across IPC.
            enqueueWeatherUpdate(
                    context = context,
                    temp = tempExtra,
                    condition = parsedCondition,
                    logTag = TAG,
                )
                .invokeOnCompletion { goAsync.finish() }
        }
    }
}

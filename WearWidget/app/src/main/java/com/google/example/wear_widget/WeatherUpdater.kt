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

import android.content.Context
import android.util.Log
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Persists weather state and pushes widget updates on an application-scoped [CoroutineScope].
 *
 * Separating fast DataStore persistence from serialized, conflated widget pushes avoids three
 * production issues on Wear OS 7+ (API 37+) push updates:
 * - Dismissing [WeatherActivity] right after a tap cancelling `triggerUpdateAll()` mid-IPC.
 * - Uncaught host push failures (`TimeoutCancellationException`, `RemoteException`, etc.) crashing
 *   UI callers.
 * - Overlapping taps or broadcasts racing over Binder and letting a stale rendered snapshot
 *   overwrite newer state.
 *
 * Production apps should inject an application-scoped repository via DI and schedule background
 * widget refreshes with WorkManager rather than relying on a singleton or `BroadcastReceiver`.
 */
internal object WeatherUpdater {
    private const val TAG = "WeatherUpdater"

    private data class PendingWrite(
        val appContext: Context,
        val generation: Long,
        val state: WeatherState,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val generation = AtomicLong(0L)
    private val persistedGeneration = AtomicLong(0L)
    private val pushedGeneration = MutableStateFlow(0L)

    // Conflated channels preserve caller ordering while keeping UI DataStore writes immediate even
    // when a widget push IPC is in flight or stalled.
    private val persistChannel = Channel<PendingWrite>(Channel.CONFLATED)
    private val pushChannel = Channel<Context>(Channel.CONFLATED)

    @Volatile private var widgetAppContext: Context? = null
    @Volatile private var widget: WeatherWidget = WeatherWidget()

    init {
        scope.launch {
            for (write in persistChannel) {
                try {
                    write.appContext.setWeatherState(write.state)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to persist weather state", e)
                }
                persistedGeneration.set(write.generation)
                pushChannel.trySend(write.appContext)
            }
        }

        scope.launch {
            for (appContext in pushChannel) {
                val targetGeneration = persistedGeneration.get()
                if (pushedGeneration.value >= targetGeneration) {
                    continue
                }
                try {
                    widgetFor(appContext).triggerUpdateAll(appContext)
                } catch (e: TimeoutCancellationException) {
                    // TimeoutCancellationException subclasses CancellationException; catch it
                    // explicitly so a host IPC timeout does not cancel this worker loop.
                    Log.w(TAG, "Timed out pushing weather widget update", e)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Error pushing weather widget update", e)
                }
                pushedGeneration.value = targetGeneration
            }
        }
    }

    private fun widgetFor(appContext: Context): WeatherWidget {
        if (widgetAppContext !== appContext) {
            widgetAppContext = appContext
            widget = WeatherWidget()
        }
        return widget
    }

    /**
     * Enqueues persistence of [state] and a serialized, conflated widget push. Returns a monotonic
     * generation token that can be passed to [awaitPush].
     */
    fun enqueueUpdate(context: Context, state: WeatherState): Long {
        val targetGeneration = generation.incrementAndGet()
        persistChannel.trySend(PendingWrite(context.applicationContext, targetGeneration, state))
        return targetGeneration
    }

    /** Suspends until a serialized widget push covering at least [targetGeneration] completes. */
    suspend fun awaitPush(targetGeneration: Long) {
        pushedGeneration.first { it >= targetGeneration }
    }
}

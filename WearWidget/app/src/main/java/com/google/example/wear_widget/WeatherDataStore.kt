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
import androidx.annotation.VisibleForTesting
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val DEFAULT_LOG_TAG = "WeatherUpdate"
private const val DEFAULT_TEMP = 72
private val KEY_TEMP = intPreferencesKey("temp")
private val KEY_CONDITION = stringPreferencesKey("condition")

private val Context.weatherDataStore: DataStore<Preferences> by
    preferencesDataStore(
        name = "weather_prefs",
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
    )

// Serialized application-scoped dispatcher and mutex so rapid taps preserve FIFO order, widget
// pushes do not overwrite newer state out of order, and refreshes survive Activity dismissal
// without adding DI or WorkManager dependencies to this sample. Production apps should inject
// an application-scoped repository and use WorkManager for background widget updates.
@OptIn(ExperimentalCoroutinesApi::class)
private val weatherUpdateDispatcher = Dispatchers.IO.limitedParallelism(1)
private val weatherUpdateScope = CoroutineScope(SupervisorJob() + weatherUpdateDispatcher)
private val weatherUpdateMutex = Mutex()

@VisibleForTesting
internal var persistWeatherState: suspend (Context, Int?, WeatherCondition?) -> WeatherState =
    { context, temp, condition ->
        context.updateWeatherState(temp = temp, condition = condition)
    }

@VisibleForTesting
internal var triggerWeatherWidgetUpdate: suspend (Context) -> Unit = { context ->
    WeatherWidget().triggerUpdateAll(context)
}

private fun Preferences.toWeatherState(): WeatherState =
    WeatherState(
        temp = this[KEY_TEMP] ?: DEFAULT_TEMP,
        condition = WeatherCondition.fromEmoji(this[KEY_CONDITION] ?: WeatherCondition.SUNNY.emoji),
    )

@VisibleForTesting
internal fun Flow<Preferences>.toWeatherStateFlow(): Flow<WeatherState> =
    catch { exception ->
            if (exception is IOException) {
                Log.e(DEFAULT_LOG_TAG, "Error reading weather preferences", exception)
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { preferences -> preferences.toWeatherState() }

val Context.weatherStateFlow: Flow<WeatherState>
    get() = weatherDataStore.data.toWeatherStateFlow()

suspend fun Context.getWeatherState(): WeatherState = weatherStateFlow.first()

suspend fun Context.setWeatherState(state: WeatherState) {
    updateWeatherState(temp = state.temp, condition = state.condition)
}

suspend fun Context.updateWeatherState(
    temp: Int? = null,
    condition: WeatherCondition? = null,
): WeatherState {
    val updatedPrefs =
        weatherDataStore.edit { preferences ->
            if (temp != null) {
                preferences[KEY_TEMP] = temp
            }
            if (condition != null) {
                preferences[KEY_CONDITION] = condition.emoji
            }
        }
    return updatedPrefs.toWeatherState()
}

internal suspend fun Context.persistAndTriggerWeatherUpdate(
    temp: Int? = null,
    condition: WeatherCondition? = null,
    logTag: String = DEFAULT_LOG_TAG,
): WeatherState? {
    val appContext = applicationContext
    return weatherUpdateMutex.withLock {
        try {
            val updated = persistWeatherState(appContext, temp, condition)
            triggerWeatherWidgetUpdate(appContext)
            Log.d(
                logTag,
                "Pushed weather update: ${updated.temp}, ${updated.condition} (${updated.condition.emoji})",
            )
            updated
        } catch (e: TimeoutCancellationException) {
            Log.w(logTag, "Timed out pushing weather widget update", e)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(logTag, "Error updating weather", e)
            null
        }
    }
}

internal fun enqueueWeatherUpdate(
    context: Context,
    temp: Int? = null,
    condition: WeatherCondition? = null,
    logTag: String = DEFAULT_LOG_TAG,
): Job {
    val appContext = context.applicationContext
    return weatherUpdateScope.launch {
        appContext.persistAndTriggerWeatherUpdate(
            temp = temp,
            condition = condition,
            logTag = logTag,
        )
    }
}

enum class WeatherCondition(val emoji: String) {
    SUNNY("☀️"),
    CLOUDY("☁️"),
    RAINY("🌧️"),
    SNOWY("❄️");

    companion object {
        private fun normalize(raw: String): String =
            raw.trim().trim('\'', '"').replace("\uFE0F", "").replace("\uFE0E", "")

        fun fromInputOrNull(input: String): WeatherCondition? {
            val normalized = normalize(input)
            return entries.find {
                normalize(it.emoji) == normalized || it.name.equals(normalized, ignoreCase = true)
            }
        }

        fun fromEmoji(emoji: String): WeatherCondition = fromInputOrNull(emoji) ?: SUNNY
    }
}

data class WeatherState(val temp: Int, val condition: WeatherCondition)

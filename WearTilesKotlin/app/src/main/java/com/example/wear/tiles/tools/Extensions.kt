/*
 * Copyright 2025-2026 The Android Open Source Project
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
package com.example.wear.tiles.tools

import android.graphics.Bitmap
import androidx.annotation.DrawableRes
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.ResourceBuilders.ImageResource
import androidx.wear.protolayout.ResourceBuilders.Resources
import androidx.wear.protolayout.layout.androidImageResource
import androidx.wear.protolayout.layout.imageResource
import androidx.wear.protolayout.material3.MaterialScope
import androidx.wear.tiles.RequestBuilders
import java.nio.ByteBuffer

// Resources extensions

fun resources(
    fn: ResourceBuilders.Resources.Builder.() -> Unit
): (RequestBuilders.ResourcesRequest) -> ResourceBuilders.Resources =
    {
        ResourceBuilders.Resources
            .Builder()
            .setVersion(it.version)
            .apply(fn)
            .build()
    }

fun Resources.Builder.addIdToImageMapping(
    id: String,
    @DrawableRes resId: Int
): Resources.Builder =
    addIdToImageMapping(
        id,
        imageResource(androidImage = androidImageResource(resId))
    )

fun Resources.Builder.addIdToImageMapping(
    id: String,
    bitmap: Bitmap
): Resources.Builder = addIdToImageMapping(id, bitmap.toImageResource())

/**
 * Merges two [Resources] objects into a new one.
 *
 * The version of the resulting [Resources] object will be taken from the receiver (the left-hand
 * side of the +).
 *
 * If both [Resources] objects contain a resource with the same ID, the one from the [other]
 * (right-hand side) will be used in the final result.
 */
operator fun Resources.plus(other: Resources): Resources {
    val combinedImageMap = this.idToImageMapping + other.idToImageMapping
    return Resources
        .Builder()
        .setVersion(this.version)
        .apply {
            for ((id, resource) in combinedImageMap) {
                addIdToImageMapping(id, resource)
            }
        }.build()
}

// DeviceParameters extensions

fun MaterialScope.isLargeScreen() = deviceConfiguration.screenWidthDp >= 225

// LayoutElementBuilders extensions

// Image extensions

fun Bitmap.toImageResource(): ImageResource {
    val safeBitmap =
        if (this.config == Bitmap.Config.RGB_565) {
            this
        } else {
            checkNotNull(this.copy(Bitmap.Config.RGB_565, false)) {
                "Failed to copy bitmap to RGB_565"
            }
        }

    val byteBuffer = ByteBuffer.allocate(safeBitmap.byteCount)
    safeBitmap.copyPixelsToBuffer(byteBuffer)
    val bytes: ByteArray = byteBuffer.array()

    return ImageResource
        .Builder()
        .setInlineResource(
            ResourceBuilders.InlineImageResource
                .Builder()
                .setData(bytes)
                .setWidthPx(safeBitmap.width)
                .setHeightPx(safeBitmap.height)
                .setFormat(ResourceBuilders.IMAGE_FORMAT_RGB_565)
                .build()
        ).build()
}

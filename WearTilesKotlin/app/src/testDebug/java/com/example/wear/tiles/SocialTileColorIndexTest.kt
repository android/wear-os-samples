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
package com.example.wear.tiles

import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.ProtoLayoutScope
import com.example.wear.tiles.golden.Contact
import com.example.wear.tiles.golden.Social
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SocialTileColorIndexTest {
    @Test
    fun socialGoldenTile_negativeHashCodeInitials_doesNotCrash() {
        val context = RuntimeEnvironment.getApplication()
        val negativeHashInitials = "J.D.S." // hashCode = -2131855543, hashCode % 3 = -1
        assertTrue("Expected negative hashCode % 3", negativeHashInitials.hashCode() % 3 < 0)

        val deviceParams =
            DeviceParametersBuilders.DeviceParameters
                .Builder()
                .setScreenWidthDp(227)
                .setScreenHeightDp(227)
                .setScreenDensity(2f)
                .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_ROUND)
                .build()
        val element =
            Social.layout(
                context,
                ProtoLayoutScope(),
                deviceParams,
                Social.SocialData(
                    listOf(
                        Contact(
                            initials = negativeHashInitials,
                            avatarResource = null
                        )
                    )
                )
            )
        assertNotNull(element)
    }
}

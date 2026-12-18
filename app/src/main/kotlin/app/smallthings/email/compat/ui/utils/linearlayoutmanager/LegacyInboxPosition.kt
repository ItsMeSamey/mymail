/*
 * Copyright 2018 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package app.smallthings.email.compat.ui.utils.linearlayoutmanager

import android.os.Parcelable
import androidx.annotation.Keep
import kotlinx.parcelize.Parcelize

// Keep the historical binary name and three-int parcel layout, not a second
// layout engine. Only vertical, forward, start-stacked inboxes were created.
@Keep
internal class LinearLayoutManager private constructor() {
    @Keep
    @Parcelize
    class SavedState(val position: Int, val offset: Int, val fromEnd: Int) : Parcelable
}

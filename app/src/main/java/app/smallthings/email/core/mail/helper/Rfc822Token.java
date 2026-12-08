/*
 * Copyright (C) 2008 The Android Open Source Project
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

package app.smallthings.email.legacy.mail.helper;


import org.jetbrains.annotations.Nullable;


/** The name and address extracted from a user-entered mailbox. */
public final class Rfc822Token {
    @Nullable private final String name;
    private final String address;

    Rfc822Token(@Nullable String name, String address) {
        this.name = name;
        this.address = address;
    }

    @Nullable
    public String getName() {
        return name;
    }

    public String getAddress() {
        return address;
    }
}

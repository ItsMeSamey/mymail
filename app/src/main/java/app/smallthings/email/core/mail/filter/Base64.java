/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package app.smallthings.email.legacy.mail.filter;

import app.smallthings.email.backend.MailNativeLibrary;

import java.util.Arrays;

/**
 * Provides Base64 encoding and decoding as defined by RFC 2045.
 *
 * <p>
 * This class implements section <cite>6.8. Base64 Content-Transfer-Encoding</cite> from RFC 2045 <cite>Multipurpose
 * Internet Mail Extensions (MIME) Part One: Format of Internet Message Bodies</cite> by Freed and Borenstein.
 * </p>
 *
 * @see <a href="http://www.ietf.org/rfc/rfc2045.txt">RFC 2045</a>
 * @author Apache Software Foundation
 * @since 1.0-dev
 * @version $Id$
 */
public class Base64 {
    public static String decode(String encoded) {
        if (encoded == null) {
            return null;
        }
        byte[] decoded = decodeBase64(encoded.getBytes());
        return new String(decoded);
    }

    public static String encode(String s) {
        if (s == null) {
            return null;
        }
        byte[] encoded = encodeBase64(s.getBytes());
        return new String(encoded);
    }

    private Base64() {}

    static byte[] update(byte[] input, int offset, int length, byte[] reuse,
            int[] state, boolean encode, int width, byte[] separator) {
        if (state[1] < 0) return reuse;
        MailNativeLibrary.INSTANCE.load();
        return transferV2(input, offset, length, input == reuse ? null : reuse, state, encode, width, separator);
    }

    private static native byte[] transferV2(byte[] input, int offset, int length, byte[] reuse,
            int[] state, boolean encode, int width, byte[] separator);

    /**
     * Encodes binary data using the base64 algorithm but does not chunk the output.
     *
     * @param binaryData
     *            binary data to encode
     * @return Base64 characters
     */
    public static byte[] encodeBase64(byte[] binaryData) {
        if (binaryData == null || binaryData.length == 0) return binaryData;
        return java.util.Base64.getEncoder().encode(binaryData);
    }

    /** Decode the legacy MIME alphabet, ignoring noise and stopping at the first pad. */
    public static byte[] decodeBase64(byte[] base64Data) {
        if (base64Data == null || base64Data.length == 0) return base64Data;
        int[] state = new int[4];
        byte[] output = new byte[(base64Data.length / 4) * 3 + 2];
        byte[] decoded = update(base64Data, 0, base64Data.length, output, state, false, 76, null);
        return Arrays.copyOf(decoded, state[3]);
    }
}

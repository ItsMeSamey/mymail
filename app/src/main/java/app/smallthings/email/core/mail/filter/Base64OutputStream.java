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

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * RFC 2045 stream. Default encoding uses 76-character lines and CRLF.
 * Custom widths round up to a quartet; nonpositive widths disable line breaks.
 * Decode ignores noise and stops at the first pad. Neither mode closes the sink.
 * Rust owns the transfer snapshot, buffer sizing and final framing.
 */
public class Base64OutputStream extends FilterOutputStream {
    private final boolean doEncode;
    private final int lineLength;
    private final byte[] lineSeparator;
    private final byte[] singleByte = new byte[1];
    private final int[] state = new int[4]; // partial quantum, used (-1 closed), column, pending bytes
    private byte[] buffer;

    public Base64OutputStream(OutputStream out) {
        this(out, true);
    }

    public Base64OutputStream(OutputStream out, boolean doEncode) {
        super(out);
        this.doEncode = doEncode;
        lineLength = 76;
        lineSeparator = null; // Rust's built-in CRLF
    }

    public Base64OutputStream(OutputStream out, boolean doEncode, int lineLength, byte[] lineSeparator) {
        super(out);
        this.doEncode = doEncode;
        this.lineLength = lineLength;
        this.lineSeparator = lineSeparator.clone();
        for (byte c : this.lineSeparator) {
            if (c == '=' || c == '+' || c == '/' || (c >= 'A' && c <= 'Z') ||
                    (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                String sep = new String(this.lineSeparator, StandardCharsets.UTF_8);
                throw new IllegalArgumentException("lineSeperator must not contain base64 characters: [" + sep + "]");
            }
        }
    }

    @Override public void write(int i) throws IOException {
        singleByte[0] = (byte) i;
        write(singleByte, 0, 1);
    }

    @Override public void write(byte[] bytes, int offset, int length) throws IOException {
        if (bytes == null) throw new NullPointerException();
        if (offset < 0 || length < 0 || offset > bytes.length - length) throw new IndexOutOfBoundsException();
        if (length == 0) return;
        update(bytes, offset, length);
        drain();
    }

    private void update(byte[] input, int offset, int length) {
        buffer = Base64.update(input, offset, length, buffer, state, doEncode, lineLength, lineSeparator);
    }

    private void drain() throws IOException {
        int count = state[3];
        if (count == 0) {
            if (state[1] < 0) buffer = null;
            return;
        }
        // Detach before calling the sink. A partial failure must not replay and a
        // reentrant write must not reuse the array whose bytes are still in flight.
        byte[] output = buffer;
        buffer = null;
        state[3] = 0;
        try {
            out.write(output, 0, count);
        } finally {
            if (state[1] >= 0 && buffer == null && output.length <= 16 * 1024) buffer = output;
        }
    }

    @Override public void flush() throws IOException {
        drain();
        out.flush();
    }

    /** Finish and flush without closing the caller's sink. */
    @Override public void close() throws IOException {
        update(singleByte, 0, -1);
        flush();
    }
}

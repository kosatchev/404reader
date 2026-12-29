/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
// Modified by 404reader in 2026: use little-endian array operations on Android API 26 and later.
package com.qyntrax.unzstd;

/** Addresses are plain byte array indices. All Zstandard fields are little-endian. */
final class SafeAccess {
    private SafeAccess() {}

    static byte getByte(Object base, long index) {
        return ((byte[]) base)[(int) index];
    }

    static short getShort(Object base, long index) {
        byte[] bytes = (byte[]) base;
        int i = (int) index;
        return (short) ((bytes[i] & 255) | (bytes[i + 1] << 8));
    }

    static int getInt(Object base, long index) {
        byte[] bytes = (byte[]) base;
        int i = (int) index;
        return (bytes[i] & 255) | ((bytes[i + 1] & 255) << 8)
                | ((bytes[i + 2] & 255) << 16) | (bytes[i + 3] << 24);
    }

    static long getLong(Object base, long index) {
        return (getInt(base, index) & 0xffff_ffffL) | ((long) getInt(base, index + 4) << 32);
    }

    static void putByte(Object base, long index, byte value) {
        ((byte[]) base)[(int) index] = value;
    }

    static void putInt(Object base, long index, int value) {
        byte[] bytes = (byte[]) base;
        int i = (int) index;
        bytes[i] = (byte) value;
        bytes[i + 1] = (byte) (value >>> 8);
        bytes[i + 2] = (byte) (value >>> 16);
        bytes[i + 3] = (byte) (value >>> 24);
    }

    static void putLong(Object base, long index, long value) {
        putInt(base, index, (int) value);
        putInt(base, index + 4, (int) (value >>> 32));
    }

    static void copyMemory(Object src, long start, Object dest, long offset, long size) {
        System.arraycopy(src, (int) start, dest, (int) offset, (int) size);
    }
}

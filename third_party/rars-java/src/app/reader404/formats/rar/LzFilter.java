/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.rar;

/** A bounded same-size transform; no archive bytecode is executed by this interface. */
interface LzFilter {
    long start();
    int length();
    void apply(byte[] data, Runnable check) throws RarException;
}

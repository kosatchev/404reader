/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.zim;

import java.io.IOException;

/** Container failures. Transport errors and cancellation retain their original types. */
public final class ZimException extends IOException {
    private static final long serialVersionUID = 1L;

    public enum Reason { INVALID, LIMIT, UNSUPPORTED }

    private final Reason reason;

    private ZimException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() { return reason; }

    static ZimException invalid(String message) { return new ZimException(Reason.INVALID, message); }
    static ZimException limit(String message) { return new ZimException(Reason.LIMIT, message); }
    static ZimException unsupported(String message) { return new ZimException(Reason.UNSUPPORTED, message); }
}

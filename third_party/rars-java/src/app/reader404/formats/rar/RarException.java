/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.rar;

import java.io.IOException;

/** Stable errors for callers; malformed input never becomes an allocation request. */
public final class RarException extends IOException {
    private static final long serialVersionUID = 1L;
    public enum Reason { INVALID, CHECKSUM, LIMIT, UNSUPPORTED, PASSWORD, VOLUMES }
    private final Reason reason;
    private final boolean truncated;

    public RarException(Reason reason, String message) {
        this(reason, message, false);
    }

    private RarException(Reason reason, String message, boolean truncated) {
        super(message);
        this.reason = reason;
        this.truncated = truncated;
    }

    public Reason reason() { return reason; }
    boolean truncated() { return truncated; }

    static RarException invalid(String message) { return new RarException(Reason.INVALID, message); }
    static RarException truncated(String message) { return new RarException(Reason.INVALID, message, true); }
    static RarException limit(String message) { return new RarException(Reason.LIMIT, message); }
    static RarException unsupported(String message) { return new RarException(Reason.UNSUPPORTED, message); }
}

package org.pbh.bigly;

/** Public, bounded diagnostics. Never serialize upstream exceptions or user data. */
final class Problem extends RuntimeException {
    private static final long serialVersionUID = 1L;
    final int httpStatus;
    final String code;

    Problem(int httpStatus, String code, String message) {
        super(message);
        this.httpStatus = httpStatus;
        this.code = code;
    }

    static void require(boolean condition, String message) {
        if (!condition) throw new Problem(400, "INVALID_ARGUMENT", message);
    }

    static Problem readOnly() {
        return new Problem(403, "READ_ONLY", "This operation may publish data");
    }

    static Problem timeout() {
        return new Problem(504, "TIMEOUT", "Operation timed out");
    }

    static Problem notReady() {
        return new Problem(503, "NOT_READY", "BiglyBT service unavailable or initializing");
    }
}

package dev.commoncents.common;

/**
 * An error that should be shown to the API client with a specific HTTP status and a
 * machine-readable code, e.g. 409 "invalid_state_transition".
 */
public class ApiException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int status;
    private final String code;

    public ApiException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    public static ApiException badRequest(String code, String message) {
        return new ApiException(400, code, message);
    }

    public static ApiException notFound(String what, String id) {
        return new ApiException(404, "resource_missing", "No such " + what + ": " + id);
    }

    public static ApiException conflict(String code, String message) {
        return new ApiException(409, code, message);
    }
}

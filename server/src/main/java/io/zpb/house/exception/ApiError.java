package io.zpb.house.exception;

/** 可安全返回界面的业务错误。 */
public final class ApiError extends RuntimeException {
    private final int http;
    private final String code;

    public ApiError(int http, String message) {
        this(
                http,
                switch (http) {
                    case 401 -> "UNAUTHENTICATED";
                    case 403 -> "FORBIDDEN";
                    case 404 -> "NOT_FOUND";
                    case 409 -> "CONFLICT";
                    case 413 -> "TOO_LARGE";
                    case 429 -> "TOO_MANY_REQUESTS";
                    default -> "INVALID_REQUEST";
                },
                message);
    }

    public ApiError(int http, String code, String message) {
        super(message);
        this.http = http;
        this.code = code;
    }

    public int http() {
        return http;
    }

    public String code() {
        return code;
    }
}

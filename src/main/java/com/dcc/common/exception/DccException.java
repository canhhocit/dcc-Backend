package com.dcc.common.exception;

import org.springframework.http.HttpStatus;

import java.util.Map;

public class DccException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final Map<String, Object> details;

    public DccException(HttpStatus status, String code, String message) {
        this(status, code, message, Map.of(), null);
    }

    public DccException(HttpStatus status, String code, String message, Map<String, Object> details) {
        this(status, code, message, details, null);
    }

    public DccException(HttpStatus status, String code, String message, Throwable cause) {
        this(status, code, message, Map.of(), cause);
    }

    public DccException(HttpStatus status, String code, String message, Map<String, Object> details, Throwable cause) {
        super(message, cause);
        this.status = status;
        this.code = code;
        this.details = details == null ? Map.of() : Map.copyOf(details);
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }

    public Map<String, Object> getDetails() {
        return details;
    }
}

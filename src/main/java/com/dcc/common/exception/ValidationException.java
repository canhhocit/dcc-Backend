package com.dcc.common.exception;

import org.springframework.http.HttpStatus;

import java.util.Map;

public class ValidationException extends DccException {

    public ValidationException(String message) {
        super(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
    }

    public ValidationException(String message, Map<String, Object> details) {
        super(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message, details);
    }
}

package com.dcc.common.exception;

import org.springframework.http.HttpStatus;

import java.util.Map;

public class ResourceNotFoundException extends DccException {

    public ResourceNotFoundException(String message) {
        super(HttpStatus.NOT_FOUND, "NOT_FOUND", message);
    }

    public ResourceNotFoundException(String message, Map<String, Object> details) {
        super(HttpStatus.NOT_FOUND, "NOT_FOUND", message, details);
    }
}

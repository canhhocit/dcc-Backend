package com.dcc.common.exception;

import org.springframework.http.HttpStatus;

import java.util.Map;

public class SshOperationException extends DccException {

    public SshOperationException(String message) {
        super(HttpStatus.BAD_GATEWAY, "SSH_ERROR", message);
    }

    public SshOperationException(String code, String message) {
        super(HttpStatus.BAD_GATEWAY, code, message);
    }

    public SshOperationException(String code, String message, Map<String, Object> details) {
        super(HttpStatus.BAD_GATEWAY, code, message, details);
    }

    public SshOperationException(String message, Throwable cause) {
        super(HttpStatus.BAD_GATEWAY, "SSH_ERROR", message, cause);
    }
}

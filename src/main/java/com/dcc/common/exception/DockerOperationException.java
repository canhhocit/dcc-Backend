package com.dcc.common.exception;

import org.springframework.http.HttpStatus;

import java.util.Map;

public class DockerOperationException extends DccException {

    public DockerOperationException(String message) {
        super(HttpStatus.BAD_GATEWAY, "DOCKER_OPERATION_FAILED", message);
    }

    public DockerOperationException(String message, Throwable cause) {
        super(HttpStatus.BAD_GATEWAY, "DOCKER_OPERATION_FAILED", message, cause);
    }

    public DockerOperationException(String message, Map<String, Object> details) {
        super(HttpStatus.BAD_GATEWAY, "DOCKER_OPERATION_FAILED", message, details);
    }
}

package com.dcc.common.exception;

import org.springframework.http.HttpStatus;

import java.util.Map;

public class DockerUnavailableException extends DccException {

    public DockerUnavailableException(String message) {
        super(HttpStatus.SERVICE_UNAVAILABLE, "DOCKER_UNAVAILABLE", message);
    }

    public DockerUnavailableException(String message, Throwable cause) {
        super(HttpStatus.SERVICE_UNAVAILABLE, "DOCKER_UNAVAILABLE", message, cause);
    }

    public DockerUnavailableException(String message, Map<String, Object> details) {
        super(HttpStatus.SERVICE_UNAVAILABLE, "DOCKER_UNAVAILABLE", message, details);
    }
}

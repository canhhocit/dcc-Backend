package com.dcc.docker.dto;

public record DockerStatusDto(
        boolean available,
        String engineVersion,
        String apiVersion,
        String os,
        String architecture,
        int containersRunning,
        int containersPaused,
        int containersStopped,
        int imagesCount,
        String message
) {
    public static DockerStatusDto unavailable(String message) {
        return new DockerStatusDto(
                false,
                null,
                null,
                null,
                null,
                0,
                0,
                0,
                0,
                message
        );
    }
}

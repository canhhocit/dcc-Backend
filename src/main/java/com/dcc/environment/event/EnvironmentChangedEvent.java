package com.dcc.environment.event;

public record EnvironmentChangedEvent(
        String environmentId,
        ChangeType changeType
) {
    public enum ChangeType {
        UPDATED,
        DELETED
    }
}

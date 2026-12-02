package com.dcc.settings.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "app_settings")
public class AppSettingsEntity {

    public static final int SINGLETON_ID = 1;

    @Id
    private Integer id = SINGLETON_ID;

    @Column(name = "metrics_interval_seconds", nullable = false)
    private int metricsIntervalSeconds = 2;

    @Column(name = "metrics_history_size", nullable = false)
    private int metricsHistorySize = 60;

    @Column(name = "default_log_tail", nullable = false)
    private int defaultLogTail = 200;

    @Column(name = "docker_command_timeout_seconds", nullable = false)
    private int dockerCommandTimeoutSeconds = 15;

    @Column(name = "docker_cli_path", nullable = false)
    private String dockerCliPath = "docker";

    @Column(name = "theme", nullable = false)
    private String theme = "light";

    @Column(name = "updated_at", nullable = false)
    private String updatedAt;

    public AppSettingsEntity() {
    }

    public Integer getId() {
        return id;
    }

    public void setId(Integer id) {
        this.id = id;
    }

    public int getMetricsIntervalSeconds() {
        return metricsIntervalSeconds;
    }

    public void setMetricsIntervalSeconds(int metricsIntervalSeconds) {
        this.metricsIntervalSeconds = metricsIntervalSeconds;
    }

    public int getMetricsHistorySize() {
        return metricsHistorySize;
    }

    public void setMetricsHistorySize(int metricsHistorySize) {
        this.metricsHistorySize = metricsHistorySize;
    }

    public int getDefaultLogTail() {
        return defaultLogTail;
    }

    public void setDefaultLogTail(int defaultLogTail) {
        this.defaultLogTail = defaultLogTail;
    }

    public int getDockerCommandTimeoutSeconds() {
        return dockerCommandTimeoutSeconds;
    }

    public void setDockerCommandTimeoutSeconds(int dockerCommandTimeoutSeconds) {
        this.dockerCommandTimeoutSeconds = dockerCommandTimeoutSeconds;
    }

    public String getDockerCliPath() {
        return dockerCliPath;
    }

    public void setDockerCliPath(String dockerCliPath) {
        this.dockerCliPath = dockerCliPath;
    }

    public String getTheme() {
        return theme;
    }

    public void setTheme(String theme) {
        this.theme = theme;
    }

    public String getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(String updatedAt) {
        this.updatedAt = updatedAt;
    }
}

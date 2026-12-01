package com.dcc.common.config;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.context.EnvironmentAware;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Ensures the parent directory of the configured SQLite database file exists
 * before HikariCP and Flyway initialize the DataSource (both during standard boot
 * and when properties are injected dynamically in tests).
 */
@Component
public class SqliteDirectoryEnvironmentPostProcessor
        implements EnvironmentPostProcessor, BeanFactoryPostProcessor, EnvironmentAware {

    private static final String SQLITE_PREFIX = "jdbc:sqlite:";

    private Environment environment;

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        ensureParentDirectory(environment.getProperty("spring.datasource.url"));
    }

    @Override
    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
        if (environment != null) {
            ensureParentDirectory(environment.getProperty("spring.datasource.url"));
        }
    }

    public static void ensureParentDirectory(String jdbcUrl) {
        if (jdbcUrl == null || !jdbcUrl.startsWith(SQLITE_PREFIX)) {
            return;
        }
        String rawPath = jdbcUrl.substring(SQLITE_PREFIX.length());
        int queryIdx = rawPath.indexOf('?');
        if (queryIdx >= 0) {
            rawPath = rawPath.substring(0, queryIdx);
        }
        if (rawPath.isBlank() || rawPath.equals(":memory:") || rawPath.startsWith("file::memory:")) {
            return;
        }
        if (rawPath.startsWith("file:")) {
            rawPath = rawPath.substring("file:".length());
        }
        Path dbPath = Paths.get(rawPath).toAbsolutePath().normalize();
        Path parent = dbPath.getParent();
        if (parent != null) {
            try {
                Files.createDirectories(parent);
            } catch (IOException ex) {
                throw new IllegalStateException("Failed to create SQLite database directory: " + parent, ex);
            }
        }
    }
}

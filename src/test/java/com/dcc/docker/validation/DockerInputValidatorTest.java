package com.dcc.docker.validation;

import com.dcc.common.exception.ValidationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DockerInputValidatorTest {

    private DockerInputValidator validator;

    @BeforeEach
    void setUp() {
        validator = new DockerInputValidator();
    }

    @ParameterizedTest
    @ValueSource(strings = {"info", "ps", "inspect", "start", "stop", "restart", "stats", "images", "pull", "rmi", "logs"})
    void allowsAllowListedSubcommands(String subcommand) {
        assertThat(validator.validateSubcommand(subcommand)).isEqualTo(subcommand);
    }

    @ParameterizedTest
    @ValueSource(strings = {"exec", "run", "rm", "system", "version", "sh", "bash", "ps;id", ""})
    void rejectsDisallowedSubcommands(String subcommand) {
        assertThatThrownBy(() -> validator.validateSubcommand(subcommand))
                .isInstanceOf(ValidationException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "a1b2c3d4e5f6",
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
            "web-app_01.prod",
            "nginx"
    })
    void acceptsValidContainerIds(String id) {
        assertThat(validator.validateContainerId(id)).isEqualTo(id);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "-f",
            "--all",
            "invalid;rm",
            "web|cat",
            "web&&whoami",
            "web$(id)",
            "web`id`",
            "web container",
            "../etc/passwd",
            "a/b"
    })
    void rejectsInvalidContainerIds(String id) {
        assertThatThrownBy(() -> validator.validateContainerId(id))
                .isInstanceOf(ValidationException.class);
    }

    @Test
    void rejectsNullAndOverlongContainerId() {
        assertThatThrownBy(() -> validator.validateContainerId(null))
                .isInstanceOf(ValidationException.class);
        String overlong = "a".repeat(129);
        assertThatThrownBy(() -> validator.validateContainerId(overlong))
                .isInstanceOf(ValidationException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "a1b2c3d4e5f6",
            "sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
            "nginx:alpine",
            "ghcr.io/acme/service:v1.2.3",
            "localhost:5000/my-app:latest"
    })
    void acceptsValidImageIds(String imageId) {
        assertThat(validator.validateImageId(imageId)).isEqualTo(imageId);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "-f",
            "nginx;rm -rf /",
            "nginx | sh",
            "nginx alpine",
            "../../secret",
            "repo//img"
    })
    void rejectsInvalidImageIds(String imageId) {
        assertThatThrownBy(() -> validator.validateImageId(imageId))
                .isInstanceOf(ValidationException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "nginx",
            "nginx:alpine",
            "library/nginx:1.25.4-alpine",
            "ghcr.io/org/repo/app:v2.0.1",
            "localhost:5000/org/app:latest",
            "nginx@sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    })
    void acceptsValidImageReferences(String ref) {
        assertThat(validator.validateImageReference(ref)).isEqualTo(ref);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "--platform=linux",
            "nginx:alpine;whoami",
            "nginx:alpine && echo pwn",
            "nginx:alpine$(id)",
            "nginx:alpine ",
            " nginx:alpine",
            "nginx/..:latest",
            "nginx//alpine",
            "nginx:",
            "nginx/"
    })
    void rejectsInvalidImageReferences(String ref) {
        assertThatThrownBy(() -> validator.validateImageReference(ref))
                .isInstanceOf(ValidationException.class);
    }

    @Test
    void validatesDockerCliPath() {
        assertThat(validator.validateDockerCliPath("docker")).isEqualTo("docker");
        assertThat(validator.validateDockerCliPath("C:\\Program Files\\Docker\\Docker\\resources\\bin\\docker.exe"))
                .isEqualTo("C:\\Program Files\\Docker\\Docker\\resources\\bin\\docker.exe");
        assertThat(validator.validateDockerCliPath("   ")).isEqualTo("docker");

        assertThatThrownBy(() -> validator.validateDockerCliPath("docker;whoami"))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> validator.validateDockerCliPath("docker | sh"))
                .isInstanceOf(ValidationException.class);
    }

    @Test
    void resolvesAndBoundsLogTail() {
        assertThat(validator.resolveLogTail(null, 200)).isEqualTo(200);
        assertThat(validator.resolveLogTail(50, 200)).isEqualTo(50);
        assertThat(validator.resolveLogTail(5000, 200)).isEqualTo(DockerInputValidator.MAX_LOG_TAIL);

        assertThatThrownBy(() -> validator.resolveLogTail(0, 200))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> validator.resolveLogTail(-10, 200))
                .isInstanceOf(ValidationException.class);
    }
}

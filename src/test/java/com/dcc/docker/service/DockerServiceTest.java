package com.dcc.docker.service;

import com.dcc.audit.service.AuditService;
import com.dcc.common.exception.DockerOperationException;
import com.dcc.common.exception.DockerUnavailableException;
import com.dcc.common.exception.ValidationException;
import com.dcc.docker.dto.ContainerActionResultDto;
import com.dcc.docker.dto.ImagePullRequest;
import com.dcc.docker.dto.ImagePullResultDto;
import com.dcc.docker.dto.ImageRemoveResultDto;
import com.dcc.docker.provider.DockerProvider;
import com.dcc.docker.validation.DockerInputValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DockerServiceTest {

    @Mock
    private DockerProvider dockerProvider;

    @Mock
    private AuditService auditService;

    private DockerService dockerService;

    @BeforeEach
    void setUp() {
        dockerService = new DockerService(dockerProvider, new DockerInputValidator(), auditService);
    }

    @Test
    void startContainerRecordsAuditOnSuccess() {
        when(dockerProvider.startContainer("web-1"))
                .thenReturn(new ContainerActionResultDto("web-1", "START", true, "Container started successfully"));

        ContainerActionResultDto result = dockerService.startContainer("web-1");

        assertThat(result.success()).isTrue();
        verify(auditService).record("CONTAINER_START", "CONTAINER", "web-1", "SUCCESS", "Container started successfully");
    }

    @Test
    void stopContainerRecordsAuditOnFailureAndRethrows() {
        when(dockerProvider.stopContainer("web-1"))
                .thenThrow(new DockerUnavailableException("Docker daemon stopped"));

        assertThatThrownBy(() -> dockerService.stopContainer("web-1"))
                .isInstanceOf(DockerUnavailableException.class);

        verify(auditService).record("CONTAINER_STOP", "CONTAINER", "web-1", "FAILED", "Docker daemon stopped");
    }

    @Test
    void restartContainerRecordsAuditOnSuccess() {
        when(dockerProvider.restartContainer("web-1"))
                .thenReturn(new ContainerActionResultDto("web-1", "RESTART", true, "Container restarted successfully"));

        dockerService.restartContainer("web-1");

        verify(auditService).record("CONTAINER_RESTART", "CONTAINER", "web-1", "SUCCESS", "Container restarted successfully");
    }

    @Test
    void pullImageRecordsAuditOnSuccessAndFailure() {
        when(dockerProvider.pullImage("nginx:alpine"))
                .thenReturn(new ImagePullResultDto("nginx:alpine", "Downloaded newer image", List.of("Downloaded newer image")));

        ImagePullResultDto result = dockerService.pullImage(new ImagePullRequest("nginx:alpine"));
        assertThat(result.reference()).isEqualTo("nginx:alpine");
        verify(auditService).record("IMAGE_PULL", "IMAGE", "nginx:alpine", "SUCCESS", "Downloaded newer image");

        when(dockerProvider.pullImage("badrepo/missing:1"))
                .thenThrow(new DockerOperationException("manifest unknown"));

        assertThatThrownBy(() -> dockerService.pullImage(new ImagePullRequest("badrepo/missing:1")))
                .isInstanceOf(DockerOperationException.class);
        verify(auditService).record(eq("IMAGE_PULL"), eq("IMAGE"), eq("badrepo/missing:1"), eq("FAILED"), contains("manifest unknown"));
    }

    @Test
    void removeImageRecordsAuditOnSuccessAndFailure() {
        when(dockerProvider.removeImage("a1b2c3d4e5f6", true))
                .thenReturn(new ImageRemoveResultDto("a1b2c3d4e5f6", true, "Image removed successfully"));

        dockerService.removeImage("a1b2c3d4e5f6", true);
        verify(auditService).record("IMAGE_REMOVE", "IMAGE", "a1b2c3d4e5f6", "SUCCESS", "Image force-removed successfully");

        when(dockerProvider.removeImage("a1b2c3d4e5f6", false))
                .thenThrow(new DockerOperationException("image is being used by running container"));

        assertThatThrownBy(() -> dockerService.removeImage("a1b2c3d4e5f6", false))
                .isInstanceOf(DockerOperationException.class);
        verify(auditService).record(eq("IMAGE_REMOVE"), eq("IMAGE"), eq("a1b2c3d4e5f6"), eq("FAILED"), contains("being used"));
    }

    @Test
    void rejectsInvalidContainerIdBeforeInvokingProviderOrAudit() {
        assertThatThrownBy(() -> dockerService.startContainer("bad;rm -rf /"))
                .isInstanceOf(ValidationException.class);

        verifyNoInteractions(dockerProvider, auditService);
    }

    @Test
    void rejectsInvalidImagePullRefBeforeInvokingProviderOrAudit() {
        assertThatThrownBy(() -> dockerService.pullImage(new ImagePullRequest("--all-tags")))
                .isInstanceOf(ValidationException.class);

        verifyNoInteractions(dockerProvider, auditService);
    }
}

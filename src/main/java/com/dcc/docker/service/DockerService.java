package com.dcc.docker.service;

import com.dcc.audit.service.AuditService;
import com.dcc.common.exception.DockerUnavailableException;
import com.dcc.common.exception.ValidationException;
import com.dcc.docker.dto.ContainerActionResultDto;
import com.dcc.docker.dto.ContainerDetailDto;
import com.dcc.docker.dto.ContainerStatsDto;
import com.dcc.docker.dto.ContainerSummaryDto;
import com.dcc.docker.dto.DockerHubImageDto;
import com.dcc.docker.dto.DockerImageDto;
import com.dcc.docker.dto.DockerStatusDto;
import com.dcc.docker.dto.DockerVolumeDto;
import com.dcc.docker.dto.ImagePullRequest;
import com.dcc.docker.dto.ImagePullResultDto;
import com.dcc.docker.dto.ImageRemoveResultDto;
import com.dcc.docker.provider.DockerProvider;
import com.dcc.docker.provider.DockerProviderResolver;
import com.dcc.docker.validation.DockerInputValidator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class DockerService {

    private final DockerProvider dockerProvider;
    private final DockerProviderResolver providerResolver;
    private final DockerInputValidator validator;
    private final AuditService auditService;

    /**
     * Local-only constructor (kept for unit tests and backwards compatibility).
     */
    public DockerService(
            DockerProvider dockerProvider,
            DockerInputValidator validator,
            AuditService auditService
    ) {
        this(dockerProvider, null, validator, auditService);
    }

    @Autowired
    public DockerService(
            DockerProvider dockerProvider,
            DockerProviderResolver providerResolver,
            DockerInputValidator validator,
            AuditService auditService
    ) {
        this.dockerProvider = dockerProvider;
        this.providerResolver = providerResolver;
        this.validator = validator;
        this.auditService = auditService;
    }

    // ---- Local (default environment) convenience methods ----

    public DockerStatusDto getStatus() {
        return getStatus(DockerProviderResolver.LOCAL_ENV_ID);
    }

    public List<ContainerSummaryDto> listContainers(boolean all) {
        return listContainers(DockerProviderResolver.LOCAL_ENV_ID, all);
    }

    public ContainerDetailDto getContainerDetail(String containerId) {
        return getContainerDetail(DockerProviderResolver.LOCAL_ENV_ID, containerId);
    }

    public ContainerActionResultDto startContainer(String containerId) {
        return startContainer(DockerProviderResolver.LOCAL_ENV_ID, containerId);
    }

    public ContainerActionResultDto stopContainer(String containerId) {
        return stopContainer(DockerProviderResolver.LOCAL_ENV_ID, containerId);
    }

    public ContainerActionResultDto restartContainer(String containerId) {
        return restartContainer(DockerProviderResolver.LOCAL_ENV_ID, containerId);
    }

    public List<ContainerStatsDto> getAllContainerStats() {
        return getAllContainerStats(DockerProviderResolver.LOCAL_ENV_ID);
    }

    public ContainerStatsDto getContainerStats(String containerId) {
        return getContainerStats(DockerProviderResolver.LOCAL_ENV_ID, containerId);
    }

    public List<DockerImageDto> listImages() {
        return listImages(DockerProviderResolver.LOCAL_ENV_ID);
    }

    public ImagePullResultDto pullImage(ImagePullRequest request) {
        return pullImage(DockerProviderResolver.LOCAL_ENV_ID, request);
    }

    public ImageRemoveResultDto removeImage(String imageId, boolean force) {
        return removeImage(DockerProviderResolver.LOCAL_ENV_ID, imageId, force);
    }

    // ---- Environment-aware methods ----

    public DockerStatusDto getStatus(String envId) {
        try {
            return provider(envId).getStatus();
        } catch (DockerUnavailableException ex) {
            return DockerStatusDto.unavailable(ex.getMessage());
        }
    }

    public List<ContainerSummaryDto> listContainers(String envId, boolean all) {
        return provider(envId).listContainers(all);
    }

    public ContainerDetailDto getContainerDetail(String envId, String containerId) {
        String validId = validator.validateContainerId(containerId);
        return provider(envId).inspectContainer(validId);
    }

    public ContainerActionResultDto startContainer(String envId, String containerId) {
        String validId = validator.validateContainerId(containerId);
        try {
            ContainerActionResultDto result = provider(envId).startContainer(validId);
            auditService.record("CONTAINER_START", "CONTAINER", validId, "SUCCESS", withEnv(envId, result.message()));
            return result;
        } catch (RuntimeException ex) {
            auditService.record("CONTAINER_START", "CONTAINER", validId, "FAILED", withEnv(envId, safeErrorMessage(ex)));
            throw ex;
        }
    }

    public ContainerActionResultDto stopContainer(String envId, String containerId) {
        String validId = validator.validateContainerId(containerId);
        try {
            ContainerActionResultDto result = provider(envId).stopContainer(validId);
            auditService.record("CONTAINER_STOP", "CONTAINER", validId, "SUCCESS", withEnv(envId, result.message()));
            return result;
        } catch (RuntimeException ex) {
            auditService.record("CONTAINER_STOP", "CONTAINER", validId, "FAILED", withEnv(envId, safeErrorMessage(ex)));
            throw ex;
        }
    }

    public ContainerActionResultDto restartContainer(String envId, String containerId) {
        String validId = validator.validateContainerId(containerId);
        try {
            ContainerActionResultDto result = provider(envId).restartContainer(validId);
            auditService.record("CONTAINER_RESTART", "CONTAINER", validId, "SUCCESS", withEnv(envId, result.message()));
            return result;
        } catch (RuntimeException ex) {
            auditService.record("CONTAINER_RESTART", "CONTAINER", validId, "FAILED", withEnv(envId, safeErrorMessage(ex)));
            throw ex;
        }
    }

    public List<ContainerStatsDto> getAllContainerStats(String envId) {
        return provider(envId).getAllContainerStats();
    }

    public ContainerStatsDto getContainerStats(String envId, String containerId) {
        String validId = validator.validateContainerId(containerId);
        return provider(envId).getContainerStats(validId);
    }

    public List<DockerImageDto> listImages(String envId) {
        return provider(envId).listImages();
    }

    public ImagePullResultDto pullImage(String envId, ImagePullRequest request) {
        if (request == null) {
            throw new ValidationException("Image pull request body must not be empty");
        }
        String validRef = validator.validateImageReference(request.reference());
        try {
            ImagePullResultDto result = provider(envId).pullImage(validRef);
            auditService.record("IMAGE_PULL", "IMAGE", validRef, "SUCCESS", withEnv(envId, result.status()));
            return result;
        } catch (RuntimeException ex) {
            auditService.record("IMAGE_PULL", "IMAGE", validRef, "FAILED", withEnv(envId, safeErrorMessage(ex)));
            throw ex;
        }
    }

    public ImageRemoveResultDto removeImage(String envId, String imageId, boolean force) {
        String validId = validator.validateImageId(imageId);
        try {
            ImageRemoveResultDto result = provider(envId).removeImage(validId, force);
            String msg = force ? "Image force-removed successfully" : result.message();
            auditService.record("IMAGE_REMOVE", "IMAGE", validId, "SUCCESS", withEnv(envId, msg));
            return result;
        } catch (RuntimeException ex) {
            auditService.record("IMAGE_REMOVE", "IMAGE", validId, "FAILED", withEnv(envId, safeErrorMessage(ex)));
            throw ex;
        }
    }

    public List<DockerVolumeDto> listVolumes(String envId) {
        return provider(envId).listVolumes();
    }

    public java.util.Map<String, Object> removeVolume(String envId, String name) {
        String validName = validator.validateVolumeName(name);
        provider(envId).removeVolume(validName);
        return java.util.Map.of("volumeName", validName, "removed", true, "message", "Volume removed successfully");
    }

    public List<DockerHubImageDto> searchHubImages(String envId, String query) {
        String validQuery = validator.validateSearchTerm(query);
        return provider(envId).searchHubImages(validQuery);
    }

    private DockerProvider provider(String envId) {
        if (DockerProviderResolver.isLocal(envId) || providerResolver == null) {
            return dockerProvider;
        }
        return providerResolver.resolve(envId);
    }

    private String withEnv(String envId, String message) {
        if (DockerProviderResolver.isLocal(envId)) {
            return message;
        }
        return "[env " + envId.trim() + "] " + message;
    }

    private String safeErrorMessage(RuntimeException ex) {
        String message = ex.getMessage();
        if (message == null || message.isBlank()) {
            return ex.getClass().getSimpleName();
        }
        return message.length() > 500 ? message.substring(0, 500) : message;
    }
}

package com.dcc.docker.service;

import com.dcc.audit.service.AuditService;
import com.dcc.common.exception.ValidationException;
import com.dcc.docker.dto.ContainerActionResultDto;
import com.dcc.docker.dto.ContainerDetailDto;
import com.dcc.docker.dto.ContainerStatsDto;
import com.dcc.docker.dto.ContainerSummaryDto;
import com.dcc.docker.dto.DockerImageDto;
import com.dcc.docker.dto.DockerStatusDto;
import com.dcc.docker.dto.ImagePullRequest;
import com.dcc.docker.dto.ImagePullResultDto;
import com.dcc.docker.dto.ImageRemoveResultDto;
import com.dcc.docker.provider.DockerProvider;
import com.dcc.docker.validation.DockerInputValidator;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class DockerService {

    private final DockerProvider dockerProvider;
    private final DockerInputValidator validator;
    private final AuditService auditService;

    public DockerService(
            DockerProvider dockerProvider,
            DockerInputValidator validator,
            AuditService auditService
    ) {
        this.dockerProvider = dockerProvider;
        this.validator = validator;
        this.auditService = auditService;
    }

    public DockerStatusDto getStatus() {
        return dockerProvider.getStatus();
    }

    public List<ContainerSummaryDto> listContainers(boolean all) {
        return dockerProvider.listContainers(all);
    }

    public ContainerDetailDto getContainerDetail(String containerId) {
        String validId = validator.validateContainerId(containerId);
        return dockerProvider.inspectContainer(validId);
    }

    public ContainerActionResultDto startContainer(String containerId) {
        String validId = validator.validateContainerId(containerId);
        try {
            ContainerActionResultDto result = dockerProvider.startContainer(validId);
            auditService.record("CONTAINER_START", "CONTAINER", validId, "SUCCESS", result.message());
            return result;
        } catch (RuntimeException ex) {
            auditService.record("CONTAINER_START", "CONTAINER", validId, "FAILED", safeErrorMessage(ex));
            throw ex;
        }
    }

    public ContainerActionResultDto stopContainer(String containerId) {
        String validId = validator.validateContainerId(containerId);
        try {
            ContainerActionResultDto result = dockerProvider.stopContainer(validId);
            auditService.record("CONTAINER_STOP", "CONTAINER", validId, "SUCCESS", result.message());
            return result;
        } catch (RuntimeException ex) {
            auditService.record("CONTAINER_STOP", "CONTAINER", validId, "FAILED", safeErrorMessage(ex));
            throw ex;
        }
    }

    public ContainerActionResultDto restartContainer(String containerId) {
        String validId = validator.validateContainerId(containerId);
        try {
            ContainerActionResultDto result = dockerProvider.restartContainer(validId);
            auditService.record("CONTAINER_RESTART", "CONTAINER", validId, "SUCCESS", result.message());
            return result;
        } catch (RuntimeException ex) {
            auditService.record("CONTAINER_RESTART", "CONTAINER", validId, "FAILED", safeErrorMessage(ex));
            throw ex;
        }
    }

    public List<ContainerStatsDto> getAllContainerStats() {
        return dockerProvider.getAllContainerStats();
    }

    public ContainerStatsDto getContainerStats(String containerId) {
        String validId = validator.validateContainerId(containerId);
        return dockerProvider.getContainerStats(validId);
    }

    public List<DockerImageDto> listImages() {
        return dockerProvider.listImages();
    }

    public ImagePullResultDto pullImage(ImagePullRequest request) {
        if (request == null) {
            throw new ValidationException("Image pull request body must not be empty");
        }
        String validRef = validator.validateImageReference(request.reference());
        try {
            ImagePullResultDto result = dockerProvider.pullImage(validRef);
            auditService.record("IMAGE_PULL", "IMAGE", validRef, "SUCCESS", result.status());
            return result;
        } catch (RuntimeException ex) {
            auditService.record("IMAGE_PULL", "IMAGE", validRef, "FAILED", safeErrorMessage(ex));
            throw ex;
        }
    }

    public ImageRemoveResultDto removeImage(String imageId, boolean force) {
        String validId = validator.validateImageId(imageId);
        try {
            ImageRemoveResultDto result = dockerProvider.removeImage(validId, force);
            String msg = force ? "Image force-removed successfully" : result.message();
            auditService.record("IMAGE_REMOVE", "IMAGE", validId, "SUCCESS", msg);
            return result;
        } catch (RuntimeException ex) {
            auditService.record("IMAGE_REMOVE", "IMAGE", validId, "FAILED", safeErrorMessage(ex));
            throw ex;
        }
    }

    private String safeErrorMessage(RuntimeException ex) {
        String message = ex.getMessage();
        if (message == null || message.isBlank()) {
            return ex.getClass().getSimpleName();
        }
        return message.length() > 500 ? message.substring(0, 500) : message;
    }
}

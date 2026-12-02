package com.dcc.docker.provider;

import com.dcc.docker.dto.ContainerActionResultDto;
import com.dcc.docker.dto.ContainerDetailDto;
import com.dcc.docker.dto.ContainerStatsDto;
import com.dcc.docker.dto.ContainerSummaryDto;
import com.dcc.docker.dto.DockerHubImageDto;
import com.dcc.docker.dto.DockerImageDto;
import com.dcc.docker.dto.DockerStatusDto;
import com.dcc.docker.dto.DockerVolumeDto;
import com.dcc.docker.dto.ImagePullResultDto;
import com.dcc.docker.dto.ImageRemoveResultDto;
import com.dcc.logs.dto.ContainerLogsDto;

import java.io.IOException;
import java.util.List;

public interface DockerProvider {

    DockerStatusDto getStatus();

    List<ContainerSummaryDto> listContainers(boolean all);

    ContainerDetailDto inspectContainer(String containerId);

    ContainerActionResultDto startContainer(String containerId);

    ContainerActionResultDto stopContainer(String containerId);

    ContainerActionResultDto restartContainer(String containerId);

    List<ContainerStatsDto> getAllContainerStats();

    ContainerStatsDto getContainerStats(String containerId);

    List<DockerImageDto> listImages();

    ImagePullResultDto pullImage(String reference);

    ImageRemoveResultDto removeImage(String imageId, boolean force);

    default List<DockerVolumeDto> listVolumes() { return List.of(); }

    default void removeVolume(String volumeName) {}

    default List<DockerHubImageDto> searchHubImages(String query) { return List.of(); }

    ContainerLogsDto getContainerLogs(String containerId, int tail, boolean timestamps);

    Process startContainerLogStream(String containerId, int tail, boolean timestamps) throws IOException;
}

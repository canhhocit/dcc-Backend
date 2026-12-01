package com.dcc.docker.parser;

import com.dcc.docker.dto.ContainerDetailDto;
import com.dcc.docker.dto.ContainerStatsDto;
import com.dcc.docker.dto.ContainerSummaryDto;
import com.dcc.docker.dto.DockerImageDto;
import com.dcc.docker.dto.DockerStatusDto;
import com.dcc.logs.dto.LogLineDto;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DockerOutputParserTest {

    private DockerOutputParser parser;

    @BeforeEach
    void setUp() {
        parser = new DockerOutputParser(new ObjectMapper());
    }

    @Test
    void parsesDockerInfoAvailable() {
        String json = """
                {
                  "ServerVersion": "27.3.1",
                  "ClientInfo": { "ApiVersion": "1.47" },
                  "OperatingSystem": "Docker Desktop",
                  "Architecture": "x86_64",
                  "ContainersRunning": 3,
                  "ContainersPaused": 1,
                  "ContainersStopped": 2,
                  "Images": 14
                }
                """;

        DockerStatusDto status = parser.parseDockerInfo(json);

        assertThat(status.available()).isTrue();
        assertThat(status.engineVersion()).isEqualTo("27.3.1");
        assertThat(status.apiVersion()).isEqualTo("1.47");
        assertThat(status.os()).isEqualTo("Docker Desktop");
        assertThat(status.architecture()).isEqualTo("x86_64");
        assertThat(status.containersRunning()).isEqualTo(3);
        assertThat(status.containersPaused()).isEqualTo(1);
        assertThat(status.containersStopped()).isEqualTo(2);
        assertThat(status.imagesCount()).isEqualTo(14);
    }

    @Test
    void parsesDockerInfoWithServerErrorsAsUnavailable() {
        String json = """
                {
                  "ServerErrors": ["error during connect: open //./pipe/docker_engine: The system cannot find the file specified."]
                }
                """;

        DockerStatusDto status = parser.parseDockerInfo(json);

        assertThat(status.available()).isFalse();
        assertThat(status.message()).contains("error during connect");
    }

    @Test
    void parsesContainerListNdjson() {
        String ndjson = """
                {"ID":"abcdef1234567890abcdef1234567890","Names":"/web-nginx","Image":"nginx:alpine","State":"running","Status":"Up 2 hours","CreatedAt":"2026-12-01 10:00:00 +0700","Ports":"0.0.0.0:8080->80/tcp, [::]:8080->80/tcp"}
                {"ID":"1111222233334444","Names":"redis-cache","Image":"redis:7","State":"exited","Status":"Exited (0) 5 minutes ago","CreatedAt":"2026-11-30 09:00:00 +0700","Ports":""}
                """;

        List<ContainerSummaryDto> containers = parser.parseContainerList(ndjson);

        assertThat(containers).hasSize(2);
        assertThat(containers.get(0).shortId()).isEqualTo("abcdef123456");
        assertThat(containers.get(0).name()).isEqualTo("web-nginx");
        assertThat(containers.get(0).ports()).containsExactly("0.0.0.0:8080->80/tcp", "[::]:8080->80/tcp");
        assertThat(containers.get(1).name()).isEqualTo("redis-cache");
        assertThat(containers.get(1).ports()).isEmpty();
    }

    @Test
    void parsesContainerDetailAndStripsEnvValuesForSecurity() {
        String inspectJson = """
                [
                  {
                    "Id": "abcdef1234567890abcdef1234567890",
                    "Name": "/api-server",
                    "Created": "2026-12-01T01:00:00Z",
                    "RestartCount": 2,
                    "Platform": "linux",
                    "State": {
                      "Status": "running",
                      "Running": true,
                      "Paused": false,
                      "StartedAt": "2026-12-01T01:00:05Z"
                    },
                    "Config": {
                      "Image": "myapp:1.0",
                      "Entrypoint": ["/docker-entrypoint.sh"],
                      "Cmd": ["nginx", "-g", "daemon off;"],
                      "Env": [
                        "DB_PASSWORD=super-secret-password-123",
                        "API_TOKEN=tok_live_99999",
                        "PLAIN_KEY"
                      ],
                      "Labels": {
                        "com.dcc.env": "local"
                      }
                    },
                    "Mounts": [
                      {
                        "Type": "bind",
                        "Source": "/host/data",
                        "Destination": "/app/data",
                        "RW": true
                      }
                    ],
                    "NetworkSettings": {
                      "Ports": {
                        "80/tcp": [{"HostIp": "127.0.0.1", "HostPort": "8081"}],
                        "443/tcp": null
                      },
                      "Networks": {
                        "bridge": {},
                        "backend-net": {}
                      }
                    }
                  }
                ]
                """;

        ContainerDetailDto detail = parser.parseContainerDetail(inspectJson);

        assertThat(detail.shortId()).isEqualTo("abcdef123456");
        assertThat(detail.name()).isEqualTo("api-server");
        assertThat(detail.image()).isEqualTo("myapp:1.0");
        assertThat(detail.state()).isEqualTo("running");
        assertThat(detail.restartCount()).isEqualTo(2);
        assertThat(detail.command()).isEqualTo("/docker-entrypoint.sh nginx -g daemon off;");
        assertThat(detail.envKeys()).containsExactly("DB_PASSWORD", "API_TOKEN", "PLAIN_KEY");
        assertThat(detail.envKeys()).noneMatch(k -> k.contains("super-secret") || k.contains("tok_live"));
        assertThat(detail.mounts()).hasSize(1);
        assertThat(detail.mounts().get(0).destination()).isEqualTo("/app/data");
        assertThat(detail.mounts().get(0).rw()).isTrue();
        assertThat(detail.ports()).hasSize(2);
        assertThat(detail.networks()).containsExactlyInAnyOrder("bridge", "backend-net");
        assertThat(detail.labels()).containsEntry("com.dcc.env", "local");
    }

    @Test
    void parsesContainerStatsNdjson() {
        String ndjson = """
                {"ID":"abcdef123456","Name":"web-nginx","CPUPerc":"1.25%","MemUsage":"50MiB / 2GiB","MemPerc":"2.44%","NetIO":"1.5kB / 500B","BlockIO":"10MB / 0B","PIDs":"12"}
                {"ID":"999988887777","Name":"stopped-box","CPUPerc":"--","MemUsage":"-- / --","MemPerc":"--","NetIO":"-- / --","BlockIO":"-- / --","PIDs":"--"}
                """;

        List<ContainerStatsDto> stats = parser.parseContainerStats(ndjson);

        assertThat(stats).hasSize(2);
        ContainerStatsDto first = stats.get(0);
        assertThat(first.containerId()).isEqualTo("abcdef123456");
        assertThat(first.cpuPercent()).isEqualTo(1.25);
        assertThat(first.memoryUsageBytes()).isEqualTo(50L * 1024 * 1024);
        assertThat(first.memoryLimitBytes()).isEqualTo(2L * 1024 * 1024 * 1024);
        assertThat(first.memoryPercent()).isEqualTo(2.44);
        assertThat(first.netInputBytes()).isEqualTo(1500L);
        assertThat(first.netOutputBytes()).isEqualTo(500L);
        assertThat(first.blockInputBytes()).isEqualTo(10_000_000L);
        assertThat(first.blockOutputBytes()).isEqualTo(0L);
        assertThat(first.pids()).isEqualTo(12);

        ContainerStatsDto second = stats.get(1);
        assertThat(second.cpuPercent()).isEqualTo(0.0);
        assertThat(second.memoryUsageBytes()).isEqualTo(0L);
        assertThat(second.pids()).isEqualTo(0);
    }

    @Test
    void parsesImagesNdjson() {
        String ndjson = """
                {"ID":"sha256:0123456789abcdef0123456789abcdef","Repository":"nginx","Tag":"alpine","Size":"43.2MB","CreatedAt":"2026-11-20 12:00:00 +0700"}
                """;

        List<DockerImageDto> images = parser.parseImages(ndjson);

        assertThat(images).hasSize(1);
        assertThat(images.get(0).shortId()).isEqualTo("0123456789ab");
        assertThat(images.get(0).repository()).isEqualTo("nginx");
        assertThat(images.get(0).tag()).isEqualTo("alpine");
        assertThat(images.get(0).sizeBytes()).isEqualTo(43_200_000L);
    }

    @Test
    void parsesLogLineWithAndWithoutTimestamps() {
        LogLineDto withTs = parser.parseLogLine("2026-12-01T07:30:31.123456789Z Server started on port 80", "stdout", true);
        assertThat(withTs.timestamp()).isEqualTo("2026-12-01T07:30:31.123456789Z");
        assertThat(withTs.stream()).isEqualTo("stdout");
        assertThat(withTs.message()).isEqualTo("Server started on port 80");

        LogLineDto withoutTs = parser.parseLogLine("Plain stderr warning", "stderr", true);
        assertThat(withoutTs.timestamp()).isNull();
        assertThat(withoutTs.stream()).isEqualTo("stderr");
        assertThat(withoutTs.message()).isEqualTo("Plain stderr warning");

        LogLineDto disabledTs = parser.parseLogLine("2026-12-01T07:30:31Z Raw line", "stdout", false);
        assertThat(disabledTs.timestamp()).isNull();
        assertThat(disabledTs.message()).isEqualTo("2026-12-01T07:30:31Z Raw line");
    }
}

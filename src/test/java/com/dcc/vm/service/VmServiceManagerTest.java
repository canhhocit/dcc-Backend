package com.dcc.vm.service;

import com.dcc.audit.service.AuditService;
import com.dcc.common.exception.ValidationException;
import com.dcc.docker.validation.DockerInputValidator;
import com.dcc.environment.service.EnvironmentService;
import com.dcc.environment.ssh.SshClientService;
import com.dcc.logs.dto.LogLineDto;
import com.dcc.settings.service.SettingsService;
import com.dcc.vm.dto.VmServiceDetailDto;
import com.dcc.vm.dto.VmServiceDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@ExtendWith(MockitoExtension.class)
class VmServiceManagerTest {

    @Mock
    private EnvironmentService environmentService;

    @Mock
    private SshClientService sshClientService;

    @Mock
    private SettingsService settingsService;

    @Mock
    private AuditService auditService;

    private VmServiceManager manager;

    @BeforeEach
    void setUp() {
        manager = new VmServiceManager(
                environmentService, sshClientService, new DockerInputValidator(), settingsService, auditService, 15
        );
    }

    @Test
    void validatesUnitNamesStrictly() {
        assertEquals("wifi-backend.service", manager.validateUnitName("wifi-backend.service"));
        assertEquals("postgresql@16-main.service", manager.validateUnitName("postgresql@16-main.service"));
        assertThrows(ValidationException.class, () -> manager.validateUnitName("nginx;rm -rf /"));
        assertThrows(ValidationException.class, () -> manager.validateUnitName("-rf"));
        assertThrows(ValidationException.class, () -> manager.validateUnitName("../etc/passwd"));
        assertEquals("/var/log/nginx/error.log", manager.validateLogFilePath("/var/log/nginx/error.log"));
        assertThrows(ValidationException.class, () -> manager.validateLogFilePath("relative/path.log"));
        assertThrows(ValidationException.class, () -> manager.validateLogFilePath("/var/log/../etc/passwd"));
    }

    @Test
    void parsesSystemctlListAndShowOutput() {
        String listOut = """
                wifi-backend.service loaded active running WiFi Captive Backend
                nginx.service        loaded active running A high performance web server
                """;
        List<VmServiceDto> list = VmServiceManager.parseServiceList(listOut);
        assertEquals(2, list.size());
        assertEquals("wifi-backend.service", list.get(0).unit());
        assertEquals("active", list.get(0).activeState());
        assertEquals("running", list.get(0).subState());

        String detailOut = """
                ===SHOW===
                Id=wifi-backend.service
                ActiveState=active
                SubState=running
                MainPID=12345
                MemoryCurrent=268435456
                ActiveEnterTimestamp=Tue 2026-12-01 15:40:00 +07
                FragmentPath=/etc/systemd/system/wifi-backend.service
                ===STATUS===
                ● wifi-backend.service - WiFi Captive Backend
                """;
        VmServiceDetailDto detail = VmServiceManager.parseServiceDetail("wifi-backend.service", detailOut);
        assertEquals(12345L, detail.mainPid());
        assertEquals(268435456L, detail.memoryCurrentBytes());
        assertEquals("active", detail.activeState());

        List<LogLineDto> logs = VmServiceManager.parseJournalLines("2026-12-01T15:40:05+0700 dc-app-01 java[123]: Started app");
        assertEquals(1, logs.size());
        assertEquals("2026-12-01T15:40:05+0700", logs.get(0).timestamp());
        assertEquals("dc-app-01 java[123]: Started app", logs.get(0).message());
    }
}

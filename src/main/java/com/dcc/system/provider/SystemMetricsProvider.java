package com.dcc.system.provider;

import com.dcc.system.dto.HostInfoDto;
import com.dcc.system.dto.SystemMetricsSnapshot;

public interface SystemMetricsProvider {

    HostInfoDto getHostInfo();

    SystemMetricsSnapshot captureSnapshot();
}

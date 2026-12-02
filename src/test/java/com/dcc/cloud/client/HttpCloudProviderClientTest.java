package com.dcc.cloud.client;

import com.dcc.cloud.dto.CloudResourceDto;
import com.dcc.cloud.entity.CloudConnectionEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HttpCloudProviderClientTest {

    @Mock private CloudHttpTransport transport;
    private HttpCloudProviderClient client;

    @BeforeEach
    void setUp() {
        client = new HttpCloudProviderClient(transport, new ObjectMapper());
    }

    @Test
    void mapsVercelProjectAndLatestDeployment() {
        when(transport.get("https://api.vercel.com/v9/projects?limit=100", "token"))
                .thenReturn(ok("{\"projects\":[{\"id\":\"prj_1\",\"name\":\"site\"}]}"));
        when(transport.get("https://api.vercel.com/v6/deployments?limit=5&target=production&projectId=prj_1", "token"))
                .thenReturn(ok("{\"deployments\":[{\"uid\":\"dpl_1\",\"readyState\":\"READY\",\"url\":\"site.vercel.app\",\"createdAt\":1730000000000,\"meta\":{\"githubCommitRef\":\"main\",\"githubCommitSha\":\"abc\"}}]}"));

        List<CloudResourceDto> resources = client.listResources(connection("VERCEL", "FE", "https://api.vercel.com"), "token");

        assertEquals(1, resources.size());
        assertEquals("READY", resources.get(0).status());
        assertEquals("https://site.vercel.app", resources.get(0).url());
        assertEquals("main", resources.get(0).branch());
        assertTrue(resources.get(0).redeployable());
    }

    @Test
    void fallsBackToLatestVercelDeploymentWhenProjectHasNoProductionDeployment() {
        when(transport.get("https://api.vercel.com/v9/projects?limit=100", "token"))
                .thenReturn(ok("{\"projects\":[{\"id\":\"prj_preview\",\"name\":\"preview-site\"}]}"));
        when(transport.get("https://api.vercel.com/v6/deployments?limit=5&target=production&projectId=prj_preview", "token"))
                .thenReturn(ok("{\"deployments\":[]}"));
        when(transport.get("https://api.vercel.com/v6/deployments?limit=1&projectId=prj_preview", "token"))
                .thenReturn(ok("{\"deployments\":[{\"uid\":\"dpl_preview\",\"readyState\":\"BUILDING\",\"url\":\"preview-site-git-feature.vercel.app\",\"createdAt\":1730000000000}]}"));

        List<CloudResourceDto> resources = client.listResources(
                connection("VERCEL", "FE", "https://api.vercel.com"), "token");

        assertEquals("BUILDING", resources.get(0).status());
        assertEquals("https://preview-site-git-feature.vercel.app", resources.get(0).url());
        assertTrue(resources.get(0).redeployable());
    }

    @Test
    void mapsRenderServiceAndLatestDeploy() {
        when(transport.get("https://api.render.com/v1/services?limit=100", "token"))
                .thenReturn(ok("[{\"service\":{\"id\":\"srv_1\",\"name\":\"api\",\"slug\":\"api-prod\",\"serviceDetails\":{\"url\":\"https://nested-api.onrender.com\"}}}]"));
        when(transport.get("https://api.render.com/v1/services/srv_1/deploys?limit=5", "token"))
                .thenReturn(ok("[{\"deploy\":{\"id\":\"dep_1\",\"status\":\"live\",\"createdAt\":\"2026-01-01T00:00:00Z\",\"commit\":{\"branch\":\"main\",\"id\":\"abc\"}}}]"));

        List<CloudResourceDto> resources = client.listResources(connection("RENDER", "BE", "https://api.render.com"), "token");

        assertEquals("LIVE", resources.get(0).status());
        assertEquals("https://nested-api.onrender.com", resources.get(0).url());
        assertEquals("main", resources.get(0).branch());
    }

    @Test
    void mapsNeonProjectBranchAndComputeStatus() {
        when(transport.get("https://console.neon.tech/api/v2/projects", "token"))
                .thenReturn(ok("{\"projects\":[{\"id\":\"project_1\",\"name\":\"db\",\"region_id\":\"aws-us-east-2\"}]}"));
        when(transport.get("https://console.neon.tech/api/v2/projects/project_1/branches", "token"))
                .thenReturn(ok("{\"branches\":[{\"name\":\"main\"}]}"));
        when(transport.get("https://console.neon.tech/api/v2/projects/project_1/endpoints", "token"))
                .thenReturn(ok("{\"endpoints\":[{\"current_state\":\"active\"}]}"));

        List<CloudResourceDto> resources = client.listResources(connection("NEON", "DB", "https://console.neon.tech"), "token");

        assertEquals("ACTIVE", resources.get(0).status());
        assertEquals("main", resources.get(0).branch());
        assertEquals("aws-us-east-2", resources.get(0).region());
    }

    @Test
    void supportsSupabaseManagementAndProjectKeyHealthModes() {
        when(transport.get("https://api.supabase.com/v1/projects", "management-token"))
                .thenReturn(ok("[{\"id\":\"project-ref\",\"name\":\"app\",\"status\":\"ACTIVE_HEALTHY\",\"region\":\"us-east-1\"}]"));
        List<CloudResourceDto> projects = client.listResources(
                connection("SUPABASE", "DB", "https://api.supabase.com"), "management-token");
        assertEquals("ACTIVE_HEALTHY", projects.get(0).status());

        when(transport.getWithApiKey("https://project-ref.supabase.co/rest/v1/", "anon-key"))
                .thenReturn(ok("{}"));
        var testResult = client.test("SUPABASE", "https://project-ref.supabase.co", "project-ref", "anon-key");
        assertTrue(testResult.reachable());
        verify(transport).getWithApiKey(anyString(), anyString());
    }

    private static CloudHttpTransport.HttpResult ok(String body) {
        return new CloudHttpTransport.HttpResult(200, body);
    }

    private static CloudConnectionEntity connection(String provider, String layer, String baseUrl) {
        CloudConnectionEntity entity = new CloudConnectionEntity();
        entity.setId("conn-1");
        entity.setName("test");
        entity.setProvider(provider);
        entity.setLayer(layer);
        entity.setBaseUrl(baseUrl);
        return entity;
    }
}

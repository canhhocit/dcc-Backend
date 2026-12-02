package com.dcc.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "dcc.auth.enabled=true"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthAndTenantIsolationTest {

    private static final Path TEST_DIR;

    static {
        try {
            TEST_DIR = Files.createTempDirectory("dcc-auth-tenant-test");
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }

    @DynamicPropertySource
    static void registerProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + TEST_DIR.resolve("auth-test.db").toString());
        registry.add("dcc.security.master-key-file", () -> TEST_DIR.resolve(".dcc-master.key").toString());
        registry.add("dcc.auth.jwt-secret-file", () -> TEST_DIR.resolve(".dcc-jwt.key").toString());
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void enforcesAuthIsolatesTenantsAndBlocksLocalHostForRegularUsers() throws Exception {
        // 1. Unauthenticated access to protected API returns 401
        mockMvc.perform(get("/api/v1/cloud/connections"))
                .andExpect(status().isUnauthorized());

        // 2. Register first user (ADMIN) and second user (USER)
        String tokenAdmin = registerAndGetToken("alice_admin", "secret123", "ADMIN");
        String tokenUser = registerAndGetToken("bob_user", "secret123", "USER");

        // 3. Regular user cannot access local machine endpoints (403) and does not see 'local' in environments
        mockMvc.perform(get("/api/v1/system/overview").param("envId", "local")
                        .header("Authorization", "Bearer " + tokenUser))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/docker/status")
                        .header("Authorization", "Bearer " + tokenUser))
                .andExpect(status().isForbidden());

        MvcResult envResUser = mockMvc.perform(get("/api/v1/environments")
                        .header("Authorization", "Bearer " + tokenUser))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(envResUser.getResponse().getContentAsString()).doesNotContain("\"id\":\"local\"");

        // 4. Admin creates a Cloud connection named 'Vercel Prod'
        MvcResult createAdminRes = mockMvc.perform(post("/api/v1/cloud/connections")
                        .header("Authorization", "Bearer " + tokenAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Vercel Prod\",\"provider\":\"VERCEL\",\"layer\":\"FE\",\"baseUrl\":\"https://api.vercel.com\",\"apiToken\":\"tok-alice\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String aliceCloudId = objectMapper.readTree(createAdminRes.getResponse().getContentAsString())
                .path("data").path("id").asText();

        // 5. Regular user does NOT see Admin's connection and cannot delete it (404)
        MvcResult listUserRes = mockMvc.perform(get("/api/v1/cloud/connections")
                        .header("Authorization", "Bearer " + tokenUser))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(objectMapper.readTree(listUserRes.getResponse().getContentAsString()).path("data").size()).isZero();

        mockMvc.perform(delete("/api/v1/cloud/connections/" + aliceCloudId)
                        .header("Authorization", "Bearer " + tokenUser))
                .andExpect(status().isNotFound());

        // 6. Regular user CAN create their own connection with the same name 'Vercel Prod'
        mockMvc.perform(post("/api/v1/cloud/connections")
                        .header("Authorization", "Bearer " + tokenUser)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Vercel Prod\",\"provider\":\"VERCEL\",\"layer\":\"FE\",\"baseUrl\":\"https://api.vercel.com\",\"apiToken\":\"tok-bob\"}"))
                .andExpect(status().isCreated());
    }

    private String registerAndGetToken(String username, String password, String expectedRole) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode root = objectMapper.readTree(res.getResponse().getContentAsString());
        assertThat(root.path("data").path("user").path("role").asText()).isEqualTo(expectedRole);
        return root.path("data").path("token").asText();
    }
}

package com.familyhome.user;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** 找回密码闭环：管理员发放一次性重置码，本人匿名设置新密码，旧密码与旧码同时失效。 */
@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:password-reset-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "spring.datasource.username=sa",
            "spring.datasource.password=",
            "spring.cloud.nacos.discovery.enabled=false",
            "family.auth.login-attempt-limit=10000",
            "family.auth.register-attempt-limit=10000",
            "family.bootstrap.enabled=true",
            "family.bootstrap.household-name=找回密码验收家庭",
            "family.bootstrap.admin-phone=19900000999"
        })
@ActiveProfiles("prod")
@AutoConfigureMockMvc(print = org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint.NONE)
class PasswordResetIntegrationTest {
    private static final String OLD_PASSWORD = UUID.randomUUID().toString();
    private static final String SECRET = UUID.randomUUID().toString() + UUID.randomUUID();
    private static final String ADMIN = "19900000999";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("FAMILY_JWT_SECRET", () -> SECRET);
        registry.add("family.bootstrap.admin-password", () -> OLD_PASSWORD);
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    private String adminToken(String password) throws Exception {
        var response =
                mvc.perform(
                                post("/api/auth/password-login")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                json.writeValueAsString(
                                                        Map.of(
                                                                "phone", ADMIN,
                                                                "password", password,
                                                                "client", "admin"))))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        return json.readTree(response.getContentAsString()).path("data").path("token").asText();
    }

    @Test
    void 重置码闭环与越权边界() throws Exception {
        String token = adminToken(OLD_PASSWORD);

        // 1. 不能给非本家庭成员发放重置码。
        String outsider = "19900001999";
        mvc.perform(
                        post("/api/users/password-reset-codes")
                                .header("Authorization", "Bearer " + token)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(json.writeValueAsString(Map.of("phone", outsider, "expiresInHours", 2))))
                .andExpect(status().isNotFound());

        // 2. 给本家庭管理员发放重置码，明文只在此响应出现。
        var response =
                mvc.perform(
                                post("/api/users/password-reset-codes")
                                        .header("Authorization", "Bearer " + token)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(json.writeValueAsString(Map.of("phone", ADMIN, "expiresInHours", 2))))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.code").isNotEmpty())
                        .andReturn()
                        .getResponse();
        String code = json.readTree(response.getContentAsString()).path("data").path("code").asText();

        // 3. 匿名凭手机号 + 重置码设置新密码（模拟忘记密码、未登录）。
        String newPassword = "Reset-" + UUID.randomUUID();
        mvc.perform(
                        post("/api/auth/password-reset-confirm")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.of(
                                                        "phone", ADMIN,
                                                        "code", code,
                                                        "password", newPassword))))
                .andExpect(status().isOk());

        // 4. 新密码可登录，旧密码已失效。
        adminToken(newPassword);
        mvc.perform(
                        post("/api/auth/password-login")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.of(
                                                        "phone", ADMIN,
                                                        "password", OLD_PASSWORD,
                                                        "client", "admin"))))
                .andExpect(status().isUnauthorized());

        // 5. 同一重置码不能复用。
        mvc.perform(
                        post("/api/auth/password-reset-confirm")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.of(
                                                        "phone", ADMIN,
                                                        "code", code,
                                                        "password", "Another-" + UUID.randomUUID()))))
                .andExpect(status().isForbidden());

        // 6. 重置码与手机号必须匹配。
        String secondToken = adminToken(newPassword);
        var second =
                mvc.perform(
                                post("/api/users/password-reset-codes")
                                        .header("Authorization", "Bearer " + secondToken)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(json.writeValueAsString(Map.of("phone", ADMIN, "expiresInHours", 2))))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        String secondCode = json.readTree(second.getContentAsString()).path("data").path("code").asText();
        mvc.perform(
                        post("/api/auth/password-reset-confirm")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                Map.of(
                                                        "phone", outsider,
                                                        "code", secondCode,
                                                        "password", "Other-" + UUID.randomUUID()))))
                .andExpect(status().isForbidden());
    }
}

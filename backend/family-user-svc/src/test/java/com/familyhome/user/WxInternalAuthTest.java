package com.familyhome.user;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import com.familyhome.user.service.WxService;

/** /internal/wx/notify 必须校验服务间令牌：无/错 token 401，正确 token 200。 */
@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:wx-internal-auth;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "spring.cloud.nacos.discovery.enabled=false",
            "family.auth.login-attempt-limit=10000",
            "family.auth.register-attempt-limit=10000"
        })
@ActiveProfiles("local")
@AutoConfigureMockMvc(print = org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint.NONE)
class WxInternalAuthTest {
    private static final String INTERNAL_TOKEN = "internal-auth-test-token-32-bytes-min";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("FAMILY_JWT_SECRET", () -> UUID.randomUUID() + "" + UUID.randomUUID());
        r.add("FAMILY_INTERNAL_TOKEN", () -> INTERNAL_TOKEN);
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @MockBean WxService wxService;

    @BeforeEach
    void stub() {
        when(wxService.notifyInternal(anyLong(), anyString(), any(), any())).thenReturn("sent");
    }

    private String body() throws Exception {
        return json.writeValueAsString(Map.of(
                "userId", 1L, "templateKey", "task-reminder", "data", Map.of("title", "t")));
    }

    @Test
    @DisplayName("无 X-Internal-Token：401，且不调用业务")
    void noTokenRejected() throws Exception {
        mvc.perform(post("/internal/wx/notify")
                        .contentType(MediaType.APPLICATION_JSON).content(body()))
                .andExpect(status().isUnauthorized());
        verify(wxService, never()).notifyInternal(anyLong(), anyString(), any(), any());
    }

    @Test
    @DisplayName("错误的 X-Internal-Token：401，且不调用业务")
    void wrongTokenRejected() throws Exception {
        mvc.perform(post("/internal/wx/notify")
                        .header("X-Internal-Token", "wrong-token")
                        .contentType(MediaType.APPLICATION_JSON).content(body()))
                .andExpect(status().isUnauthorized());
        verify(wxService, never()).notifyInternal(anyLong(), anyString(), any(), any());
    }

    @Test
    @DisplayName("正确的 X-Internal-Token：200，业务被调用一次，响应仍是 ApiResponse")
    void correctTokenPasses() throws Exception {
        mvc.perform(post("/internal/wx/notify")
                        .header("X-Internal-Token", INTERNAL_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON).content(body()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.result").value("sent"));
        verify(wxService, times(1)).notifyInternal(anyLong(), anyString(), any(), any());
    }
}

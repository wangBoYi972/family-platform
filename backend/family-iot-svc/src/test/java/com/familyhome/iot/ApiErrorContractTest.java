package com.familyhome.iot;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.familyhome.common.api.ApiResponse;
import com.familyhome.security.ApiErrors;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * 全站唯一异常出口的契约测试：HTTP 状态码 == body.code，body 恒为 ApiResponse{code,msg,data}，
 * 绝不退回 Spring 默认错误体 {timestamp,status,error,path}。
 */
class ApiErrorContractTest {

    private MockMvc mvc;
    private final ObjectMapper json = new ObjectMapper();

    @RestController
    static class ProbeController {
        @GetMapping("/err/401")
        void unauthorized() {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "nope");
        }

        @GetMapping("/err/403")
        void forbidden() {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "nope");
        }

        @GetMapping("/err/404")
        void notFound() {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "nope");
        }

        @GetMapping("/err/409")
        void conflict() {
            throw new DuplicateKeyException("dup");
        }

        @GetMapping("/err/429")
        void tooMany() {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "slow down");
        }

        @GetMapping("/err/500")
        void boiler() {
            throw new RuntimeException("boom");
        }

        @GetMapping("/err/state")
        void badState() {
            throw new IllegalStateException("bad");
        }
    }

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new ProbeController())
                .setControllerAdvice(new ApiErrors())
                .build();
    }

    private void assertContract(String path, int expectedCode) throws Exception {
        var result = mvc.perform(get(path)).andReturn();
        assertThat(result.getResponse().getStatus()).as("HTTP status").isEqualTo(expectedCode);
        JsonNode body = json.readTree(result.getResponse().getContentAsString());
        assertThat(body.has("code")).as("body 必须是 ApiResponse，含 code 字段").isTrue();
        assertThat(body.has("msg")).isTrue();
        assertThat(body.has("data")).isTrue();
        assertThat(body.get("code").asInt()).as("body.code").isEqualTo(expectedCode);
        // 不得出现 Spring 默认错误体的特征字段
        assertThat(body.has("timestamp")).isFalse();
        assertThat(body.has("error")).isFalse();
        assertThat(body.has("path")).isFalse();
    }

    @Test
    @DisplayName("401/403/404/409/429/500 六码：status == body.code 且 body 恒为 ApiResponse")
    void allStatusCodesShareOneShape() throws Exception {
        assertContract("/err/401", 401);
        assertContract("/err/403", 403);
        assertContract("/err/404", 404);
        assertContract("/err/409", 409);
        assertContract("/err/429", 429);
        assertContract("/err/500", 500);
    }

    @Test
    @DisplayName("从 GlobalExceptionHandler 并入的 IllegalStateException 仍被接住为 500 + ApiResponse")
    void illegalStateStillHandled() throws Exception {
        assertContract("/err/state", 500);
    }

    @Test
    @DisplayName("ApiResponse.success/failure 结构与冻结契约一致")
    void apiResponseShapeFrozen() {
        ApiResponse<Void> ok = ApiResponse.success(null);
        assertThat(ok.code()).isEqualTo(0);
        assertThat(ok.msg()).isNotBlank();
        assertThat(ok.data()).isNull();
        ApiResponse<Void> fail = ApiResponse.failure(429, "slow");
        assertThat(fail.code()).isEqualTo(429);
        assertThat(fail.msg()).isEqualTo("slow");
        assertThat(fail.data()).isNull();
    }
}

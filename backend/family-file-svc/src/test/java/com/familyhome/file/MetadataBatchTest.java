package com.familyhome.file;

import static org.assertj.core.api.Assertions.*;

import com.familyhome.file.dto.FileUploadDTO;
import com.familyhome.file.service.FileService;
import com.familyhome.security.SessionPrincipal;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;

/** 批量元数据端点：家庭隔离、缺失不进 Map、非法 id/>30 整批 400。 */
@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:file-batch-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "spring.cloud.nacos.discovery.enabled=false"
        })
@ActiveProfiles("local")
class MetadataBatchTest {
    private static final java.nio.file.Path ROOT;

    static {
        try {
            ROOT = java.nio.file.Files.createTempDirectory("family-file-batch-test-");
        } catch (java.io.IOException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("FAMILY_JWT_SECRET", () -> UUID.randomUUID() + "" + UUID.randomUUID());
        r.add("FAMILY_FILE_ROOT", () -> ROOT.toString());
    }

    @Autowired FileService service;

    private final SessionPrincipal owner = new SessionPrincipal(1, 10, "MEMBER", "test", "family");
    private final SessionPrincipal stranger = new SessionPrincipal(2, 20, "MEMBER", "test", "family");

    private String uploadPng(String name) throws Exception {
        byte[] png = new byte[] {
            (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0, 0, 0, 0, 0
        };
        return service.upload(owner, new FileUploadDTO(
                new MockMultipartFile("file", name, "image/png", png), "FAMILY")).id();
    }

    @Test
    @DisplayName("批量返回自己的文件；跨家庭调用不返回其它家庭的文件")
    void batchScoping() throws Exception {
        String mine = uploadPng("mine.png");
        var map = service.metadataBatch(owner, mine);
        assertThat(map).containsKey(mine);

        // 另一个家庭用同样的 id 查：查不到（不泄漏元数据）
        assertThat(service.metadataBatch(stranger, mine)).isEmpty();
    }

    @Test
    @DisplayName("查不到的 id 不进 Map；重复 id 去重")
    void missingAndDedup() throws Exception {
        String mine = uploadPng("dedup.png");
        var map = service.metadataBatch(owner, mine + "," + mine + "," + UUID.randomUUID());
        assertThat(map).containsOnlyKeys(mine);
    }

    @Test
    @DisplayName("非法 id 或超过 30 个：整批 400")
    void invalidIdsRejected() throws Exception {
        assertThatThrownBy(() -> service.metadataBatch(owner, "not-a-uuid"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400");
        var ids = new StringJoiner(",");
        for (int i = 0; i < 31; i++) ids.add(UUID.randomUUID().toString());
        assertThatThrownBy(() -> service.metadataBatch(owner, ids.toString()))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400");
    }

    @Test
    @DisplayName("空 ids 返回空 Map，不报错")
    void blankIdsReturnEmpty() {
        assertThat(service.metadataBatch(owner, "")).isEmpty();
        assertThat(service.metadataBatch(owner, null)).isEmpty();
    }
}

package com.familyhome.content;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.familyhome.api.file.feign.FileFeignClient;
import com.familyhome.api.file.vo.FileApiVO;
import com.familyhome.common.api.ApiResponse;
import com.familyhome.content.dto.EntrySaveDTO;
import com.familyhome.content.service.EntryService;
import com.familyhome.security.SessionPrincipal;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;

/** 批量 metadata：30 个 id 只触发一次 Feign，且保留 visibility/mime 校验与缺文件 404。 */
@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:batch-meta-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "spring.cloud.nacos.discovery.enabled=false"
        })
@ActiveProfiles("local")
class BatchMetadataTest {
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("FAMILY_JWT_SECRET", () -> UUID.randomUUID() + "" + UUID.randomUUID());
    }

    @Autowired EntryService entries;
    @MockBean FileFeignClient files;

    private final SessionPrincipal owner = new SessionPrincipal(11, 101, "ADMIN", "test", "family");

    private static String uuid(int i) {
        return String.format("%08x-0000-0000-0000-%012x", i, i);
    }

    @Test
    @DisplayName("30 个文件 id：metadataBatch 只调 1 次，单条 metadata 一次不调")
    void batchIsSingleCall() {
        List<String> ids = new ArrayList<>();
        for (int i = 1; i <= 30; i++) ids.add(uuid(i));
        Map<String, FileApiVO> m = new HashMap<>();
        ids.forEach(id -> m.put(id, new FileApiVO(id, 101L, 11L, "a.png", "image/png", 1L, "FAMILY")));
        when(files.metadataBatch(anyString(), anyString())).thenReturn(ApiResponse.success(m));

        var dto = new EntrySaveDTO("批量图", "正文", LocalDate.now(), false, false, "FAMILY", String.join(",", ids));
        entries.create(owner, "unused", "dynamics", dto);

        verify(files, times(1)).metadataBatch(anyString(), anyString());
        verify(files, never()).metadata(anyString(), anyString());
    }

    @Test
    @DisplayName("批量返回缺某个 id：抛 404（文件不存在或无权访问）")
    void missingIdIsNotFound() {
        String f1 = uuid(1);
        String missing = uuid(2);
        when(files.metadataBatch(anyString(), anyString()))
                .thenReturn(ApiResponse.success(Map.of(
                        f1, new FileApiVO(f1, 101L, 11L, "a.png", "image/png", 1L, "FAMILY"))));
        var dto = new EntrySaveDTO("缺文件", "正文", LocalDate.now(), false, false, "FAMILY", f1 + "," + missing);
        assertThatThrownBy(() -> entries.create(owner, "unused", "dynamics", dto))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("404");
    }

    @Test
    @DisplayName("共享内容引用 PRIVATE 文件：仍被拒绝 400")
    void privateFileRejectedForSharedEntry() {
        String f1 = uuid(1);
        when(files.metadataBatch(anyString(), anyString()))
                .thenReturn(ApiResponse.success(Map.of(
                        f1, new FileApiVO(f1, 101L, 11L, "a.png", "image/png", 1L, "PRIVATE"))));
        var dto = new EntrySaveDTO("共享", "正文", LocalDate.now(), false, false, "FAMILY", f1);
        assertThatThrownBy(() -> entries.create(owner, "unused", "dynamics", dto))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400");
    }

    @Test
    @DisplayName("相册引用非图片：仍被拒绝 400")
    void nonImageRejectedForAlbum() {
        String f1 = uuid(1);
        when(files.metadataBatch(anyString(), anyString()))
                .thenReturn(ApiResponse.success(Map.of(
                        f1, new FileApiVO(f1, 101L, 11L, "a.pdf", "application/pdf", 1L, "FAMILY"))));
        var dto = new EntrySaveDTO("相册", "正文", LocalDate.now(), false, false, "FAMILY", f1);
        assertThatThrownBy(() -> entries.create(owner, "unused", "albums", dto))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400");
    }
}

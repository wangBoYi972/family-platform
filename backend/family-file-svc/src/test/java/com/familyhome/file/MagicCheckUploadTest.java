package com.familyhome.file;

import static org.assertj.core.api.Assertions.*;

import com.familyhome.file.dto.FileUploadDTO;
import com.familyhome.file.service.FileService;
import com.familyhome.security.SessionPrincipal;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;

/** 魔数校验开启时：扩展名与真实类型不符一律 400；一致时正常上传。 */
@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:magic-check-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "spring.cloud.nacos.discovery.enabled=false",
            "family.file.magic-check.enabled=true"
        })
@ActiveProfiles("local")
class MagicCheckUploadTest {
    private static final java.nio.file.Path ROOT;

    static {
        try {
            ROOT = java.nio.file.Files.createTempDirectory("family-magic-test-");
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

    private static final byte[] PNG = new byte[] {
        (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0, 0, 0, 0, 0
    };
    private static final byte[] PDF = "%PDF-1.4\n".getBytes(StandardCharsets.US_ASCII);

    @Test
    @DisplayName("扩展名 .png 但内容是 PDF：400 拒绝")
    void disguisedPdfRejected() {
        assertThatThrownBy(() -> service.upload(owner, new FileUploadDTO(
                        new MockMultipartFile("file", "fake.png", "image/png", PDF), "FAMILY")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400");
    }

    @Test
    @DisplayName("无法识别魔数（纯文本改名 .png）：400 拒绝")
    void plainTextRejected() {
        assertThatThrownBy(() -> service.upload(owner, new FileUploadDTO(
                        new MockMultipartFile("file", "fake.png", "image/png",
                                "just text".getBytes(StandardCharsets.UTF_8)), "FAMILY")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400");
    }

    @Test
    @DisplayName("真实 PNG：上传成功，mime=image/png，内容完整")
    void realPngAccepted() throws Exception {
        var file = service.upload(owner, new FileUploadDTO(
                new MockMultipartFile("file", "real.png", "image/png", PNG), "FAMILY"));
        assertThat(file.mime()).isEqualTo("image/png");
        assertThat(service.download(owner, file.id()).resource().getContentAsByteArray()).isEqualTo(PNG);
    }
}

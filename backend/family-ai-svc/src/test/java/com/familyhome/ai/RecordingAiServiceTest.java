package com.familyhome.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.familyhome.ai.config.AiConfigStore;
import com.familyhome.ai.config.AiProperties;
import com.familyhome.ai.dto.MinutesRequest;
import com.familyhome.ai.dto.TranscribeRequest;
import com.familyhome.ai.service.AsrService;
import com.familyhome.ai.service.MinutesService;
import com.familyhome.ai.service.ModelSelector;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * 转写与纪要的边界行为。
 *
 * <p>真正的模型调用在 {@code AiEndpointTest} 那种本地假服务器里验证成本高、收益低；
 * 这里锁住两件容易悄悄坏掉的事：容器格式嗅探（错了模型直接判格式不支持）
 * 和「未配置时不装作能转写」。
 */
class RecordingAiServiceTest {

    private final ObjectMapper json = new ObjectMapper();

    private AiProperties properties() {
        try {
            Path config = Files.createTempFile("ai-recording-test", ".json");
            Files.deleteIfExists(config);
            return new AiProperties(
                    false, null, "http://127.0.0.1:1", "qwen-plus", null, 3, "qwen3-asr-flash",
                    null, "http://127.0.0.1:1", null, null, config.toString(),
                    10_000L, 60_000L, 20_000L, 60_000L, 60_000L, 100_000L, 1, 3, 300, false);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private AiConfigStore store(AiProperties properties) {
        AiConfigStore store = new AiConfigStore(json, properties);
        store.init();
        return store;
    }

    private String tempConfig() {
        try {
            Path file = Files.createTempFile("ai-recording-test", ".json");
            Files.deleteIfExists(file);
            return file.toString();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("按文件头识别容器格式：下载接口一律 octet-stream，靠扩展名会判错")
    void detectsContainerByMagicBytes() {
        assertThat(AsrService.detectMime(new byte[] {0x1A, 0x45, (byte) 0xDF, (byte) 0xA3, 0, 0}))
                .isEqualTo("audio/webm");
        assertThat(AsrService.detectMime("OggS....".getBytes(StandardCharsets.US_ASCII)))
                .isEqualTo("audio/ogg");
        assertThat(AsrService.detectMime("RIFF....WAVE".getBytes(StandardCharsets.US_ASCII)))
                .isEqualTo("audio/wav");
        assertThat(AsrService.detectMime("fLaC....".getBytes(StandardCharsets.US_ASCII)))
                .isEqualTo("audio/flac");
        assertThat(AsrService.detectMime("ID3....".getBytes(StandardCharsets.US_ASCII)))
                .isEqualTo("audio/mpeg");
        assertThat(AsrService.detectMime(new byte[] {(byte) 0xFF, (byte) 0xFB, 0x10, 0x00}))
                .isEqualTo("audio/mpeg");
        // 认不出来的容器按 m4a 兜底：iOS 录出来就是这格式
        assertThat(AsrService.detectMime(new byte[] {0x00, 0x00, 0x00, 0x20, 0x66, 0x74}))
                .isEqualTo("audio/mp4");
    }

    @Test
    @DisplayName("AI 未配置时转写直接 503，不去下载文件也不假装成功")
    void transcribeRequiresConfiguration() {
        AiProperties properties = properties();
        AsrService service = new AsrService(properties, store(properties), json);
        assertThatThrownBy(() -> service.transcribe(new TranscribeRequest("file-1"), null))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    @DisplayName("转写超时映射为 502，不无限占用线程")
    void transcribeTimeoutMapsToBadGateway() throws Exception {
        HttpServer fake = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        fake.createContext("/api/files/f1/download", ex -> {
            byte[] audio = "OggS....".getBytes(StandardCharsets.US_ASCII);
            ex.sendResponseHeaders(200, audio.length);
            ex.getResponseBody().write(audio);
            ex.close();
        });
        fake.createContext("/chat/completions", ex -> {
            try {
                Thread.sleep(1500);   // 远超 200ms 的转写预算
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        fake.start();
        try {
            String baseUrl = "http://127.0.0.1:" + fake.getAddress().getPort();
            AiProperties properties = new AiProperties(true, "test-key", baseUrl, "qwen-plus", "", 3,
                    "qwen3-asr-flash", null, baseUrl, null, null, tempConfig(),
                    10_000L, 60_000L, 20_000L, 200L, 60_000L, 100_000L,
                    1, 3, 300, false);
            AsrService service = new AsrService(properties, store(properties), json);

            long start = System.currentTimeMillis();
            assertThatThrownBy(() -> service.transcribe(new TranscribeRequest("f1"), "Bearer t"))
                    .isInstanceOf(ResponseStatusException.class)
                    .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode())
                            .isEqualTo(HttpStatus.BAD_GATEWAY));
            assertThat(System.currentTimeMillis() - start).isLessThan(3_000L);
        } finally {
            fake.stop(0);
        }
    }

    @Test
    @DisplayName("AI 未配置时生成纪要直接 503")
    void minutesRequireConfiguration() {
        AiProperties properties = properties();
        MinutesService service = new MinutesService(properties, store(properties),
                new ModelSelector(properties), json);
        MinutesRequest request = new MinutesRequest("周末安排", List.of("小明"), "周六上午去医院", 90_000);
        assertThatThrownBy(() -> service.generate(request))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }
}

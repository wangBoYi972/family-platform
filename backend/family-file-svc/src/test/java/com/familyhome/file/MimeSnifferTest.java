package com.familyhome.file;

import static org.assertj.core.api.Assertions.*;

import com.familyhome.file.util.MimeSniffer;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 魔数识别表：图片/PDF/音频/OOXML 各类型 + 无法识别返回 null。 */
class MimeSnifferTest {
    private static byte[] hex(String s) {
        String clean = s.replace(" ", "").replace("..", "00");
        byte[] out = new byte[clean.length() / 2];
        for (int i = 0; i < out.length; i++)
            out[i] = (byte) Integer.parseInt(clean.substring(i * 2, i * 2 + 2), 16);
        return out;
    }

    @Test
    @DisplayName("常见图片与 PDF 魔数")
    void imagesAndPdf() {
        assertThat(MimeSniffer.detect(hex("FF D8 FF E0"))).isEqualTo("image/jpeg");
        assertThat(MimeSniffer.detect(hex("89 50 4E 47 0D 0A 1A 0A"))).isEqualTo("image/png");
        assertThat(MimeSniffer.detect(hex("47 49 46 38 39 61"))).isEqualTo("image/gif");
        byte[] webp = hex("52 49 46 46 00 00 00 00 57 45 42 50");
        assertThat(MimeSniffer.detect(webp)).isEqualTo("image/webp");
        assertThat(MimeSniffer.detect("%PDF-1.4".getBytes(StandardCharsets.US_ASCII)))
                .isEqualTo("application/pdf");
    }

    @Test
    @DisplayName("音频魔数（对齐 AsrService.detectMime）")
    void audio() {
        assertThat(MimeSniffer.detect(hex("1A 45 DF A3"))).isEqualTo("audio/webm");
        assertThat(MimeSniffer.detect("OggS".getBytes(StandardCharsets.US_ASCII))).isEqualTo("audio/ogg");
        byte[] wav = hex("52 49 46 46 00 00 00 00 57 41 56 45");
        assertThat(MimeSniffer.detect(wav)).isEqualTo("audio/wav");
        assertThat(MimeSniffer.detect("fLaC".getBytes(StandardCharsets.US_ASCII))).isEqualTo("audio/flac");
        assertThat(MimeSniffer.detect("ID3".getBytes(StandardCharsets.US_ASCII))).isEqualTo("audio/mpeg");
        assertThat(MimeSniffer.detect(hex("FF FB 90 00"))).isEqualTo("audio/mpeg");
        byte[] mp4 = hex("00 00 00 18 66 74 79 70 4D 34 41 20");
        assertThat(MimeSniffer.detect(mp4)).isEqualTo("audio/mp4");
    }

    @Test
    @DisplayName("无法识别（纯文本/空/过短）返回 null")
    void unrecognized() {
        assertThat(MimeSniffer.detect("plain text file".getBytes(StandardCharsets.UTF_8))).isNull();
        assertThat(MimeSniffer.detect(new byte[0])).isNull();
        assertThat(MimeSniffer.detect(hex("FF"))).isNull();
        assertThat(MimeSniffer.detect(null)).isNull();
    }

    @Test
    @DisplayName("ZIP 容器但不是 OOXML：无法识别，返回 null")
    void plainZipNotRecognized() {
        // PK 头但无 word/document.xml / xl/workbook.xml
        assertThat(MimeSniffer.detect(hex("50 4B 03 04 00 00 00 00"))).isNull();
    }
}

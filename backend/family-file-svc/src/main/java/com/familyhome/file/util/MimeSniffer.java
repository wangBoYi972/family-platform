package com.familyhome.file.util;

import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.io.ByteArrayInputStream;

/**
 * 按文件头（魔数）判定真实 MIME，防止"改扩展名即绕过类型校验"。
 *
 * <p>判定表与 family-ai-svc 的 AsrService.detectMime(byte[]) 对齐（音频部分），
 * 并补充图片/PDF/OOXML。返回 null 表示无法识别，交由调用方按策略拒绝或降级。
 */
public final class MimeSniffer {
    private MimeSniffer() {}

    public static String detect(byte[] data) {
        if (data == null || data.length < 3) return null;
        // 图片
        if (startsWith(data, 0xFF, 0xD8, 0xFF)) return "image/jpeg";
        if (startsWith(data, 0x89, 0x50, 0x4E, 0x47)) return "image/png";
        if (startsWith(data, 0x47, 0x49, 0x46, 0x38)) return "image/gif";
        if (startsWith(data, 0x52, 0x49, 0x46, 0x46)
                && data.length >= 12 && ascii(data, 8, 12).equals("WEBP")) return "image/webp";
        // PDF
        if (startsWith(data, 0x25, 0x50, 0x44, 0x46)) return "application/pdf";
        // 音频（对齐 AsrService.detectMime）
        if (startsWith(data, 0x1A, 0x45, 0xDF, 0xA3)) return "audio/webm";
        if (startsWith(data, 0x4F, 0x67, 0x67, 0x53)) return "audio/ogg";
        if (startsWith(data, 0x52, 0x49, 0x46, 0x46)
                && data.length >= 12 && ascii(data, 8, 12).equals("WAVE")) return "audio/wav";
        if (startsWith(data, 0x66, 0x4C, 0x61, 0x43)) return "audio/flac";
        if (startsWith(data, 0x49, 0x44, 0x33)) return "audio/mpeg";
        if ((data[0] & 0xFF) == 0xFF && (data[1] & 0xE0) == 0xE0) return "audio/mpeg";
        // MP4/M4A：ftyp box 在第 4 字节
        if (data.length >= 12 && ascii(data, 4, 8).equals("ftyp")) {
            String brand = ascii(data, 8, 12);
            return brand.startsWith("M4A") ? "audio/mp4" : "video/mp4";
        }
        // OOXML 是 ZIP 容器：PK 03 04，需看内部条目区分 docx/xlsx
        if (startsWith(data, 0x50, 0x4B, 0x03, 0x04)) {
            try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(data))) {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    String name = entry.getName().toLowerCase(Locale.ROOT);
                    if (name.startsWith("word/document.xml"))
                        return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
                    if (name.startsWith("xl/workbook.xml"))
                        return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
                }
            } catch (Exception ignored) {
                // 无法解析的 ZIP 视为不可识别
            }
        }
        return null;
    }

    private static boolean startsWith(byte[] data, int... head) {
        if (data.length < head.length) return false;
        for (int i = 0; i < head.length; i++)
            if ((data[i] & 0xFF) != head[i]) return false;
        return true;
    }

    private static String ascii(byte[] data, int from, int to) {
        if (to > data.length) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) sb.append((char) (data[i] & 0xFF));
        return sb.toString();
    }
}

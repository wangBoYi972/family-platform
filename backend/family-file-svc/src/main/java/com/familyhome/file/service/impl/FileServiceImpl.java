package com.familyhome.file.service.impl;

import org.springframework.beans.factory.annotation.Autowired;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.familyhome.common.api.PageQuery;
import com.familyhome.file.converter.FileConverter;
import com.familyhome.file.dto.FileUploadDTO;
import com.familyhome.file.mapper.FamilyFileMapper;
import com.familyhome.file.model.FamilyFile;
import com.familyhome.file.service.FileService;
import com.familyhome.file.storage.FileStorage;
import com.familyhome.file.util.MimeSniffer;
import com.familyhome.file.vo.*;
import com.familyhome.security.SessionPrincipal;
import com.familyhome.messaging.OutboxEventStore;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.*;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class FileServiceImpl implements FileService {
    @Autowired
    private FamilyFileMapper files;
    @Autowired
    private FileStorage storage;
    @Autowired
    private OutboxEventStore outbox;
    @org.springframework.beans.factory.annotation.Value("${family.file.magic-check.enabled:true}")
    private boolean magicCheckEnabled = true;
    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(FileServiceImpl.class);
    private static final Map<String, String> MIME =
            Map.ofEntries(
                    Map.entry("jpg", "image/jpeg"),
                    Map.entry("jpeg", "image/jpeg"),
                    Map.entry("png", "image/png"),
                    Map.entry("webp", "image/webp"),
                    Map.entry("pdf", "application/pdf"),
                    Map.entry("txt", "text/plain"),
                    Map.entry(
                            "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
                    Map.entry("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
                    Map.entry("mp3", "audio/mpeg"),
                    Map.entry("m4a", "audio/mp4"),
                    Map.entry("aac", "audio/aac"),
                    Map.entry("wav", "audio/wav"),
                    Map.entry("webm", "video/webm"),
                    Map.entry("mp4", "video/mp4"));

    /**
     * 魔数 MIME 与扩展名 MIME 是否一致。部分等价类型允许互通：
     * m4a 魔数判定为 audio/mp4，扩展名表写 audio/mp4；webm 魔数判为 audio/webm，
     * 扩展名表写 video/webm——这类同容器不同用途的按主类型放行。
     */
    private static boolean mimeMatches(String actual, String declared) {
        if (actual.equals(declared)) return true;
        return Set.of(actual, declared).equals(Set.of("audio/mp4", "audio/m4a"))
                || Set.of(actual, declared).equals(Set.of("audio/webm", "video/webm"))
                || Set.of(actual, declared).equals(Set.of("audio/mpeg", "audio/aac"));
    }

    private LambdaQueryWrapper<FamilyFile> readable(SessionPrincipal p) {
        return new LambdaQueryWrapper<FamilyFile>()
                .eq(FamilyFile::getHouseholdId, p.householdId())
                .eq(FamilyFile::getDeleted, false)
                .and(
                        q ->
                                q.eq(FamilyFile::getVisibility, "FAMILY")
                                        .or()
                                        .eq(FamilyFile::getOwnerId, p.userId()));
    }

    @Transactional(readOnly = true)
    public List<FileVO> list(SessionPrincipal p, PageQuery page, String keyword) {
        LambdaQueryWrapper<FamilyFile> w = readable(p);
        String text = keyword == null ? "" : keyword.trim();
        if (!text.isEmpty())
            // 同上：关键字必须自成一组，否则会和「全家可见 / 自己上传」的 OR 组混在一起
            w.and(x -> x.like(FamilyFile::getName, text).or().like(FamilyFile::getMime, text));
        return files
                .selectList(w.orderByDesc(FamilyFile::getCreatedAt).last(page.limitClause()))
                .stream()
                .map(FileConverter::toVO)
                .toList();
    }

    @Transactional(rollbackFor = Exception.class)
    public FileVO upload(SessionPrincipal p, FileUploadDTO input) throws IOException {
        var file = input.file();
        String visibility = input.visibility();
        if (!Set.of("FAMILY", "PRIVATE").contains(visibility)
                || file.isEmpty()
                || file.getSize() > 20L * 1024 * 1024)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文件为空、过大或权限不正确");
        String name =
                Optional.ofNullable(file.getOriginalFilename())
                        .orElse("附件")
                        .replace('\\', '_')
                        .replace('/', '_')
                        .replace('\r', '_')
                        .replace('\n', '_');
        if (name.length() > 200) name = name.substring(name.length() - 200);
        int dotIndex = name.lastIndexOf('.');
        if (dotIndex <= 0 || dotIndex == name.length() - 1)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "无法识别文件类型，请确保文件名包含扩展名");
        String ext = name.substring(dotIndex + 1).toLowerCase(Locale.ROOT);
        String mime = MIME.get(ext);
        if (mime == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持该文件类型");

        // 先读 byte[] 再写存储：魔数校验需要 peek 文件头，且 storage.save 只消费一次流。
        byte[] bytes = file.getBytes();
        if (magicCheckEnabled) {
            String actual = MimeSniffer.detect(bytes);
            if (actual == null || !mimeMatches(actual, mime))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文件真实类型与扩展名不符");
        }
        String id = UUID.randomUUID().toString();
        try {
            storage.save(id, new java.io.ByteArrayInputStream(bytes), bytes.length);
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "文件保存失败，请稍后重试");
        }
        var f = new FamilyFile();
        f.setId(id);
        f.setHouseholdId(p.householdId());
        f.setOwnerId(p.userId());
        f.setName(name);
        f.setMime(mime);
        f.setSizeBytes(file.getSize());
        f.setVisibility(visibility);
        f.setDeleted(false);
        f.setCreatedAt(LocalDateTime.now());
        try {
            files.insert(f);
        } catch (RuntimeException ex) {
            try {
                storage.delete(id);
            } catch (IOException ignored) {
                // 元数据落库失败时尽力清理对象；清理失败交由运维手工回收。
            }
            throw ex;
        }
        outbox.append("file", id, "file.uploaded", p.householdId(),
                Map.of("fileId", id, "name", name, "mime", mime, "visibility", visibility));
        return FileConverter.toVO(f);
    }

    private FamilyFile find(SessionPrincipal p, String id) {
        if (!id.matches("[a-f0-9-]{36}")) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var f = files.selectOne(readable(p).eq(FamilyFile::getId, id));
        if (f == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "文件不存在或无权访问");
        return f;
    }

    @Transactional(readOnly = true)
    public FileVO metadata(SessionPrincipal p, String id) {
        return FileConverter.toVO(find(p, id));
    }

    /** 批量元数据：一次查询取回多个 id，复用 readable() 保证家庭隔离；查不到/无权的不进 Map。 */
    @Transactional(readOnly = true)
    public Map<String, FileVO> metadataBatch(SessionPrincipal p, String ids) {
        if (ids == null || ids.isBlank()) return Map.of();
        var parts = java.util.Arrays.stream(ids.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .distinct()
                .toList();
        if (parts.size() > 30)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文件数量不能超过 30 个");
        for (String id : parts)
            if (!id.matches("[a-f0-9-]{36}"))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "无效的文件 ID 格式");
        if (parts.isEmpty()) return Map.of();
        Map<String, FileVO> result = new HashMap<>();
        for (FamilyFile f : files.selectList(readable(p).in(FamilyFile::getId, parts))) {
            result.put(f.getId(), FileConverter.toVO(f));
        }
        return result;
    }

    @Transactional(readOnly = true)
    public FileDownloadVO download(SessionPrincipal p, String id) {
        var f = find(p, id);
        try {
            Resource resource = storage.load(id);
            return new FileDownloadVO(f.getName(), resource);
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "文件内容缺失");
        }
    }

    @Transactional
    public void delete(SessionPrincipal p, String id) {
        var f = find(p, id);
        if (!p.admin() && !Objects.equals(f.getOwnerId(), p.userId()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅上传者或管理员可删除");
        files.update(
                null,
                new LambdaUpdateWrapper<FamilyFile>()
                        .eq(FamilyFile::getId, id)
                        .eq(FamilyFile::getHouseholdId, p.householdId())
                        .set(FamilyFile::getDeleted, true));
        // 元数据软删后必须回收对象存储，否则 blob 会永久残留占用空间。
        // 回收失败不能回滚软删（用户已看不到该文件），记录日志交由运维清理。
        try {
            storage.delete(id);
        } catch (IOException ex) {
            log.warn("对象存储清理失败，待手工回收 fileId={}", id, ex);
        }
        outbox.append("file", id, "file.deleted", p.householdId(), Map.of("fileId", id));
    }
}

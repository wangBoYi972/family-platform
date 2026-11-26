package com.familyhome.api.file.feign;

import com.familyhome.api.file.vo.FileApiVO;
import com.familyhome.common.api.ApiResponse;
import java.util.Map;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

@FeignClient(
        name = "family-file-svc",
        contextId = "familyFileClient",
        url = "${family.clients.file-url:}")
public interface FileFeignClient {
    @GetMapping("/api/files/{id}/metadata")
    ApiResponse<FileApiVO> metadata(
            @RequestHeader("Authorization") String bearer, @PathVariable("id") String id);

    /**
     * 批量查询文件元数据（一次请求取回多个 id，替代保存内容时的 N+1 单条调用）。
     *
     * <p>入参 ids 为逗号分隔的文件 id，最多 30 个；服务端复用 readable() 做家庭/可见性过滤，
     * 查不到或无权访问的文件**不会**出现在返回的 Map 中，调用方据此判为不可用引用。
     */
    @GetMapping("/api/files/metadata/batch")
    ApiResponse<Map<String, FileApiVO>> metadataBatch(
            @RequestHeader("Authorization") String bearer, @RequestParam("ids") String ids);
}

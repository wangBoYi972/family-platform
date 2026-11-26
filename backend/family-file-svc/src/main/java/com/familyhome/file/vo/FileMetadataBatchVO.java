package com.familyhome.file.vo;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 批量文件元数据响应。
 *
 * <p>对外 JSON 结构与 {@code Map<String, FileVO>} 完全一致（以文件 id 为键的扁平对象），
 * 因此 Feign 客户端 {@code ApiResponse<Map<String, FileApiVO>>} 与内容服务的消费逻辑无需改动；
 * 但它是一个具名 VO，满足「控制器响应必须使用明确 VO」的架构约束。
 *
 * <p>语义：只包含调用者有权读取的文件；查不到或无权访问的 id 不会出现在结果中。
 */
public class FileMetadataBatchVO extends LinkedHashMap<String, FileVO> {

    public FileMetadataBatchVO() {
        super();
    }

    public FileMetadataBatchVO(Map<String, FileVO> source) {
        super(source == null ? Map.of() : source);
    }
}

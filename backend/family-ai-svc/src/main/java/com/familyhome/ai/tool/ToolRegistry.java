package com.familyhome.ai.tool;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.familyhome.ai.tool.definition.ToolDefinition;
import com.familyhome.ai.tool.result.ToolResult;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 工具注册中心。
 *
 * <p>负责：
 * <ul>
 *   <li>管理所有可用工具
 *   <li>提供工具定义列表（发给模型）
 *   <li>根据名称分发工具调用
 *   <li>在执行前做参数白名单校验——模型参数绝不能直接当权限依据透传给下游
 * </ul>
 *
 * <p>实现类通过构造函数注入所有 {@link Tool} Bean，自动注册。
 */
@Component
public class ToolRegistry {
    private static final Logger log = LoggerFactory.getLogger(ToolRegistry.class);
    private static final List<String> TASK_STATUSES = List.of("TODO", "IN_PROGRESS", "COMPLETED");

    private final Map<String, Tool> tools = new ConcurrentHashMap<>();
    private final List<Tool> toolList;
    private final ObjectMapper json;

    /** 兼容历史调用点。 */
    public ToolRegistry(List<Tool> toolList) {
        this(toolList, new ObjectMapper());
    }

    @Autowired
    public ToolRegistry(List<Tool> toolList, ObjectMapper json) {
        this.toolList = toolList;
        this.json = json;
    }

    @PostConstruct
    public void init() {
        for (Tool tool : toolList) {
            tools.put(tool.getName(), tool);
            log.info("注册 AI 工具：{}", tool.getName());
        }
    }

    /** 获取所有工具的定义（用于每次对话请求）。 */
    public List<ToolDefinition> getDefinitions() {
        return tools.values().stream()
                .map(Tool::getDefinition)
                .toList();
    }

    /**
     * 执行一次工具调用。
     *
     * @param name 工具名称
     * @param argumentsJson 参数 JSON
     * @param bearer 用户 token
     * @return 执行结果（成功或失败都包装在 ToolResult 里）
     */
    public ToolResult execute(String name, String argumentsJson, String bearer) {
        Tool tool = tools.get(name);
        if (tool == null) {
            log.warn("未知工具：{}", name);
            return ToolResult.failure("未知工具: " + name);
        }
        ToolResult invalid = validate(name, argumentsJson);
        if (invalid != null) return invalid;
        try {
            return tool.execute(argumentsJson, bearer);
        } catch (RuntimeException e) {
            log.error("工具调用失败：{}, 参数：{}", name, argumentsJson, e);
            return ToolResult.failure("查询失败: " + e.getMessage());
        }
    }

    /**
     * 服务端强校验：模型给的参数必须过白名单，非法值回传可纠正的错误让模型自己改，
     * 绝不把模型输出当成「用户权限」或「查询范围」的依据。
     */
    private ToolResult validate(String name, String argumentsJson) {
        JsonNode args;
        try {
            args = argumentsJson == null || argumentsJson.isBlank()
                    ? json.createObjectNode()
                    : json.readTree(argumentsJson);
        } catch (JsonProcessingException e) {
            return ToolResult.failure("工具参数不是合法 JSON");
        }
        if (args == null || !args.isObject()) return ToolResult.failure("工具参数必须是 JSON 对象");

        if ("list_tasks".equals(name)) {
            JsonNode status = args.path("status");
            if (!status.isMissingNode() && !status.isNull()) {
                String value = status.asText("");
                if (!value.isEmpty() && !TASK_STATUSES.contains(value))
                    return ToolResult.failure("status 非法，只能是 TODO / IN_PROGRESS / COMPLETED");
            }
        } else if ("search_family_data".equals(name)) {
            String keyword = args.path("keyword").asText("").trim();
            if (keyword.length() < 2) return ToolResult.failure("搜索关键字至少 2 个字");
            if (keyword.length() > 50) return ToolResult.failure("搜索关键字不能超过 50 个字");
        }
        return null;
    }
}

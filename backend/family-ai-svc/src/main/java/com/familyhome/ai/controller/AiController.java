package com.familyhome.ai.controller;

import com.familyhome.ai.config.AiConfigStore;
import com.familyhome.ai.dto.AiHistoryMessage;
import com.familyhome.ai.dto.ChatRequest;
import com.familyhome.ai.service.AiHistoryService;
import com.familyhome.ai.service.AiQuotaGuard;
import com.familyhome.ai.service.AiService;
import com.familyhome.common.api.ApiResponse;
import com.familyhome.security.SessionPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * AI 家庭助手对话端点。响应是 SSE 流：回答逐段推送（打字机效果），
 * 模型调用工具查询家庭数据时先推 tool 事件，前端显示「正在查询…」。
 *
 * 工具查询以用户自己的 token 转发，权限由被调用方校验——AI 看到的
 * 永远不超过这个用户自己能看到的范围。
 */
@RestController
@RequestMapping("/api/ai")
public class AiController {

    private static final Logger log = LoggerFactory.getLogger(AiController.class);

    @Autowired
    private AiService service;

    @Autowired
    private AiHistoryService history;

    @Autowired
    private AiConfigStore config;

    @Autowired
    private AiQuotaGuard quota;

    /** 当前用户自己的助手历史。未配置模型时也能读，换设备不至于一片空白。 */
    @GetMapping("/history")
    public ApiResponse<List<AiHistoryMessage>> history(HttpServletRequest request) {
        return ApiResponse.success(history.recent(SessionPrincipal.from(request)));
    }

    /**
     * 把升级前只存在本机的历史补进库。库里已有记录时原样返回，不重复写入。
     */
    @PostMapping("/history/import")
    public ApiResponse<List<AiHistoryMessage>> importHistory(HttpServletRequest request,
                                                             @Valid @RequestBody ChatRequest input) {
        return ApiResponse.success(history.importIfEmpty(SessionPrincipal.from(request), input.messages()));
    }

    @PostMapping(value = "/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public void chat(HttpServletRequest request, HttpServletResponse response,
                     @Valid @RequestBody ChatRequest input) throws IOException {
        SessionPrincipal principal = SessionPrincipal.from(request);   // 未登录直接 401，SSE 都不开
        // 空对话不拦会在模型侧抛错：此时响应已声明 text/event-stream，
        // 全局异常处理器写不出 JSON，前端只能拿到一个 500。提前挡成 400，提示才看得懂。
        if (input.messages() == null || input.messages().isEmpty())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请先输入内容");
        // 配置检查必须排在拿 writer 之前：一旦 response 的流被取走，这里再抛异常，
        // 全局异常处理器就写不出 JSON 错误体（Tomcat 抛 getWriter() has already been called），
        // 前端只能看到空响应的 503，连「未配置」这个原因都拿不到。
        if (!config.effective().usable())
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "AI 助手未配置");
        // 并发占位与日配额预检必须在取 writer 之前：一旦声明了 SSE，异常就写不出 JSON 错误体。
        // 每用户并发=1，同一时刻第二个请求直接 429，超时重发不会把模型账单翻倍。
        Long userId = principal.userId();
        quota.acquire(userId);
        try {
            // 提问先落库：模型中途断了，这句问题也还在，换台设备打开看得到。
            // 带 clientId 时同一提问只插一次，超时重发不会变成两行。
            String question = history.latestUserText(input.messages());
            if (question != null) history.remember(principal, "user", question, input.clientId());
            response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            PrintWriter writer = response.getWriter();
            StringBuilder reply = new StringBuilder();
            // 同步写流：Tomcat 已开启 Java 21 虚拟线程，长连接不再占用平台线程；
            // 保持同步写法可沿用现有鉴权过滤器链与断线即停的语义。
            service.chat(input.messages(), request.getHeader("Authorization"), line -> {
                writer.write("data: " + line + "\n\n");
                writer.flush();
                history.absorb(line, reply);
            }, userId);
            try {
                history.remember(principal, "assistant", reply.toString());
            } catch (RuntimeException ex) {
                // 用户已经看到回答。落库失败只记日志，不能再往已经开始的 SSE 里抛 500。
                log.warn("AI 回答已返回，但写入历史失败: userId={}", userId, ex);
            }
        } finally {
            // 异常、超时、断线都要释放槽位，否则用户会被自己的僵尸占位挡住下一次提问
            quota.release(userId);
        }
    }
}

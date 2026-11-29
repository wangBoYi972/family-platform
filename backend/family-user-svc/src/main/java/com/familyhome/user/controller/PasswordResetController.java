package com.familyhome.user.controller;

import com.familyhome.common.api.ApiResponse;
import com.familyhome.security.SessionPrincipal;
import com.familyhome.user.dto.PasswordResetConfirmDTO;
import com.familyhome.user.dto.PasswordResetIssueDTO;
import com.familyhome.user.service.PasswordResetService;
import com.familyhome.user.vo.PasswordResetCodeVO;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

/** 找回密码：管理员发放一次性重置码；本人匿名凭手机号 + 重置码自助设置新密码。 */
@RestController
@RequestMapping("/api")
public class PasswordResetController {
    @Autowired
    private PasswordResetService service;

    /** 管理员为指定家庭成员发放重置码，明文只在此响应中出现一次。 */
    @PostMapping("/users/password-reset-codes")
    public ApiResponse<PasswordResetCodeVO> issue(
            HttpServletRequest request, @Valid @RequestBody PasswordResetIssueDTO input) {
        return ApiResponse.success(service.issue(SessionPrincipal.from(request), input));
    }

    @GetMapping("/users/password-reset-codes")
    public ApiResponse<List<PasswordResetCodeVO>> list(HttpServletRequest request) {
        return ApiResponse.success(service.list(SessionPrincipal.from(request)));
    }

    @DeleteMapping("/users/password-reset-codes/{id}")
    public ApiResponse<Void> revoke(HttpServletRequest request, @PathVariable long id) {
        service.revoke(SessionPrincipal.from(request), id);
        return ApiResponse.success(null);
    }

    /** 匿名入口：网关白名单放行，服务内按手机号限流并校验重置码。 */
    @PostMapping("/auth/password-reset-confirm")
    public ApiResponse<Void> confirm(@Valid @RequestBody PasswordResetConfirmDTO input) {
        service.confirm(input);
        return ApiResponse.success(null);
    }
}

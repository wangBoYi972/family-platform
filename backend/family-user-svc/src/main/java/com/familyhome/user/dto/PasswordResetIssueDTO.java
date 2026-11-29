package com.familyhome.user.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;

/** 管理员为指定家庭成员发放一次性密码重置码。 */
public record PasswordResetIssueDTO(
        @Pattern(regexp = "^1[0-9]{10}$", message = "手机号格式错误") String phone,
        @Min(1) @Max(168) Integer expiresInHours) {}

package com.familyhome.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 匿名凭手机号 + 重置码自助设置新密码。 */
public record PasswordResetConfirmDTO(
        @Pattern(regexp = "^1[0-9]{10}$", message = "手机号格式错误") String phone,
        @NotBlank(message = "请输入重置码") String code,
        @NotBlank @Size(min = 12, max = 64) String password) {
    @Override
    public String toString() {
        return "PasswordResetConfirmDTO[phone=" + phone + ", code与密码已隐藏]";
    }
}

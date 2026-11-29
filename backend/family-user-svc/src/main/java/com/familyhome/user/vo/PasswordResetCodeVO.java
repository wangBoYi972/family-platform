package com.familyhome.user.vo;

/** 发放结果：明文只在创建时返回一次，之后列表只能看到尾号。 */
public record PasswordResetCodeVO(Long id, String phone, String code, String hint, String expiresAt) {}

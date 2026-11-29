package com.familyhome.user.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/** 找回密码的一次性重置码。库内仅留哈希与展示用尾号，明文不落库。 */
@TableName("family_password_reset_code")
@Data
public class PasswordResetCode {
    @TableId(type = IdType.AUTO)
    private Long id;

    private Long householdId;
    private String phone;
    private String codeHash;
    private String codeHint;
    private Boolean enabled;
    private LocalDateTime expiresAt;
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime usedAt;
}

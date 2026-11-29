-- 找回密码：管理员为本家庭成员发放一次性重置码，本人匿名凭手机号 + 重置码自助设置新密码。
-- 只保存 SHA-256 哈希，明文仅在发放接口返回一次；重置码与账号一一绑定，成功后立即置为失效。
CREATE TABLE family_password_reset_code (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    household_id BIGINT NOT NULL,
    phone VARCHAR(32) NOT NULL,
    code_hash VARCHAR(64) NOT NULL,
    code_hint VARCHAR(8) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    expires_at TIMESTAMP NOT NULL,
    created_by BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    used_at TIMESTAMP NULL,
    CONSTRAINT uk_password_reset_hash UNIQUE (code_hash),
    CONSTRAINT fk_password_reset_household FOREIGN KEY (household_id) REFERENCES family_household(id)
);

CREATE INDEX idx_password_reset_phone ON family_password_reset_code (phone);

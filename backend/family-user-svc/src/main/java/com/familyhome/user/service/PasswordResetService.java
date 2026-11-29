package com.familyhome.user.service;

import com.familyhome.security.SessionPrincipal;
import com.familyhome.user.dto.PasswordResetConfirmDTO;
import com.familyhome.user.dto.PasswordResetIssueDTO;
import com.familyhome.user.vo.PasswordResetCodeVO;
import java.util.List;

/** 找回密码：管理员发放一次性重置码，本人匿名自助设置新密码。 */
public interface PasswordResetService {
    /** 管理员为本家庭成员发放重置码，明文仅返回一次。 */
    PasswordResetCodeVO issue(SessionPrincipal principal, PasswordResetIssueDTO request);

    /** 管理员查看本家庭已发放的重置码（只有尾号，不含明文）。 */
    List<PasswordResetCodeVO> list(SessionPrincipal principal);

    /** 管理员作废未使用的重置码。 */
    void revoke(SessionPrincipal principal, long id);

    /** 匿名凭手机号 + 重置码设置新密码，成功后重置码立即失效并撤销全部会话。 */
    void confirm(PasswordResetConfirmDTO request);
}

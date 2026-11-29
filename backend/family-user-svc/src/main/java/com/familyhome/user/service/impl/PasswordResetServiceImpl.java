package com.familyhome.user.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.familyhome.security.SessionPrincipal;
import com.familyhome.user.config.DbClock;
import com.familyhome.user.dto.PasswordResetConfirmDTO;
import com.familyhome.user.dto.PasswordResetIssueDTO;
import com.familyhome.user.mapper.AuthSessionMapper;
import com.familyhome.user.mapper.FamilyUserMapper;
import com.familyhome.user.mapper.PasswordResetCodeMapper;
import com.familyhome.user.mapper.UserCredentialMapper;
import com.familyhome.user.mapper.WhitelistEntryMapper;
import com.familyhome.user.model.AuthSession;
import com.familyhome.user.model.FamilyUser;
import com.familyhome.user.model.PasswordResetCode;
import com.familyhome.user.model.UserCredential;
import com.familyhome.user.model.WhitelistEntry;
import com.familyhome.user.security.InviteCodeGenerator;
import com.familyhome.user.security.LoginRateLimiter;
import com.familyhome.user.security.PasswordHasher;
import com.familyhome.user.service.PasswordResetService;
import com.familyhome.user.vo.PasswordResetCodeVO;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** 找回密码实现。重置码只存哈希、绑定手机号、一次性；新密码写入与撤销会话在同一事务内。 */
@Service
public class PasswordResetServiceImpl implements PasswordResetService {
    private static final int HOUSEHOLD_LIMIT = 20;

    @Autowired private PasswordResetCodeMapper resetCodes;
    @Autowired private WhitelistEntryMapper whitelist;
    @Autowired private FamilyUserMapper users;
    @Autowired private UserCredentialMapper credentials;
    @Autowired private AuthSessionMapper sessions;
    @Autowired private PasswordHasher hasher;
    @Autowired private InviteCodeGenerator generator;
    @Autowired private DbClock clock;
    @Autowired private LoginRateLimiter rateLimiter;

    @Value("${family.auth.register-attempt-limit:5}")
    private int attemptLimit;

    @Override
    @Transactional
    public PasswordResetCodeVO issue(SessionPrincipal principal, PasswordResetIssueDTO request) {
        principal.requireAdmin();
        String phone = request.phone();
        // 只能给本家庭的启用成员发放，避免给外部手机号生成可重置凭据。
        var target = whitelist.selectOne(
                new LambdaQueryWrapper<WhitelistEntry>()
                        .eq(WhitelistEntry::getPhone, phone)
                        .eq(WhitelistEntry::getHouseholdId, principal.householdId())
                        .eq(WhitelistEntry::getEnabled, true));
        if (target == null)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "成员不存在或已停用");

        long active = resetCodes.selectCount(
                new LambdaQueryWrapper<PasswordResetCode>()
                        .eq(PasswordResetCode::getHouseholdId, principal.householdId())
                        .eq(PasswordResetCode::getEnabled, true));
        if (active >= HOUSEHOLD_LIMIT)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "未使用的重置码过多，请先作废旧码");

        String plain = generator.generate();
        String hash = generator.hash(generator.normalize(plain));
        for (int i = 0; i < 5 && resetCodes.selectCount(
                        new LambdaQueryWrapper<PasswordResetCode>().eq(PasswordResetCode::getCodeHash, hash))
                > 0; i++) {
            plain = generator.generate();
            hash = generator.hash(generator.normalize(plain));
        }
        int hours = request.expiresInHours() == null ? 2 : request.expiresInHours();
        var code = new PasswordResetCode();
        code.setHouseholdId(principal.householdId());
        code.setPhone(phone);
        code.setCodeHash(hash);
        code.setCodeHint(generator.hint(generator.normalize(plain)));
        code.setEnabled(true);
        code.setExpiresAt(clock.now().plusHours(hours));
        code.setCreatedBy(principal.userId());
        code.setCreatedAt(LocalDateTime.now());
        resetCodes.insert(code);
        return new PasswordResetCodeVO(code.getId(), phone, plain, code.getCodeHint(), code.getExpiresAt().toString());
    }

    @Override
    public List<PasswordResetCodeVO> list(SessionPrincipal principal) {
        principal.requireAdmin();
        return resetCodes.selectList(
                        new LambdaQueryWrapper<PasswordResetCode>()
                                .eq(PasswordResetCode::getHouseholdId, principal.householdId())
                                .orderByDesc(PasswordResetCode::getId))
                .stream()
                .map(code -> new PasswordResetCodeVO(
                        code.getId(), code.getPhone(), null, code.getCodeHint(), String.valueOf(code.getExpiresAt())))
                .toList();
    }

    @Override
    @Transactional
    public void revoke(SessionPrincipal principal, long id) {
        principal.requireAdmin();
        var target = resetCodes.selectOne(
                new LambdaQueryWrapper<PasswordResetCode>()
                        .eq(PasswordResetCode::getId, id)
                        .eq(PasswordResetCode::getHouseholdId, principal.householdId()));
        if (target == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "重置码不存在");
        resetCodes.update(
                null,
                new LambdaUpdateWrapper<PasswordResetCode>()
                        .eq(PasswordResetCode::getId, id)
                        .eq(PasswordResetCode::getHouseholdId, principal.householdId())
                        .set(PasswordResetCode::getEnabled, false));
    }

    @Override
    @Transactional
    public void confirm(PasswordResetConfirmDTO request) {
        // 匿名入口按手机号限流，避免重置码被批量试错。
        rateLimiter.checkAndIncrement("password-reset", request.phone(), attemptLimit);

        var code = resetCodes.lockByHash(generator.hash(generator.normalize(request.code())));
        if (code == null || !Boolean.TRUE.equals(code.getEnabled()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "重置码无效，请向管理员索取新的重置码");
        if (!request.phone().equals(code.getPhone()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "重置码与该手机号不匹配");
        if (code.getExpiresAt() != null && code.getExpiresAt().isBefore(clock.now()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "重置码已过期，请向管理员索取新的重置码");

        var entry = whitelist.selectOne(
                new LambdaQueryWrapper<WhitelistEntry>()
                        .eq(WhitelistEntry::getPhone, request.phone())
                        .eq(WhitelistEntry::getHouseholdId, code.getHouseholdId())
                        .eq(WhitelistEntry::getEnabled, true));
        if (entry == null)
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该手机号未开通或已停用");

        // 新密码写入、重置码失效、会话撤销在同一事务提交，避免出现「密码改了但码还能用」。
        var credential = new UserCredential();
        credential.setPhone(request.phone());
        credential.setPasswordHash(hasher.encode(request.password()));
        credential.setChangedAt(LocalDateTime.now());
        var existing = credentials.selectById(request.phone());
        if (existing == null) credentials.insert(credential);
        else {
            credentials.updateById(credential);
            credentials.recordAttempt(request.phone(), 0, null);
        }
        resetCodes.update(
                null,
                new LambdaUpdateWrapper<PasswordResetCode>()
                        .eq(PasswordResetCode::getId, code.getId())
                        .set(PasswordResetCode::getEnabled, false)
                        .set(PasswordResetCode::getUsedAt, LocalDateTime.now()));
        FamilyUser user =
                users.selectOne(new LambdaQueryWrapper<FamilyUser>().eq(FamilyUser::getPhone, request.phone()));
        if (user != null)
            sessions.update(
                    null,
                    new LambdaUpdateWrapper<AuthSession>()
                            .eq(AuthSession::getUserId, user.getId())
                            .set(AuthSession::getRevoked, true));
    }
}

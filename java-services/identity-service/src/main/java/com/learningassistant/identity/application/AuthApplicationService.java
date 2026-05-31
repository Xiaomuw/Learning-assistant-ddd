package com.learningassistant.identity.application;

import com.learningassistant.identity.domain.IdentityUser;
import com.learningassistant.identity.domain.IdentityUserRepository;
import com.learningassistant.identity.domain.RefreshTokenRepository;
import com.learningassistant.identity.domain.RefreshTokenSession;
import com.learningassistant.identity.domain.RegisterCodeChallenge;
import com.learningassistant.identity.domain.RegisterCodeRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthApplicationService {
    private static final String REGISTER_MESSAGE = "如果该邮箱可以注册，验证码会发送到邮箱，请检查收件箱。";

    private final IdentityUserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final RegisterCodeRepository registerCodeRepository;
    private final PasswordHasher passwordHasher;
    private final JwtTokenService jwtTokenService;
    private final TokenHashingService tokenHashingService;
    private final AuthApplicationProperties properties;
    private final Clock clock;

    public AuthApplicationService(
            IdentityUserRepository userRepository,
            RefreshTokenRepository refreshTokenRepository,
            RegisterCodeRepository registerCodeRepository,
            PasswordHasher passwordHasher,
            JwtTokenService jwtTokenService,
            TokenHashingService tokenHashingService,
            AuthApplicationProperties properties
    ) {
        this.userRepository = userRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.registerCodeRepository = registerCodeRepository;
        this.passwordHasher = passwordHasher;
        this.jwtTokenService = jwtTokenService;
        this.tokenHashingService = tokenHashingService;
        this.properties = properties;
        this.clock = Clock.systemUTC();
    }

    @Transactional
    public RegisterCodeDispatch sendRegisterCode(String email) {
        String normalizedEmail = normalizeEmail(email);
        Instant now = Instant.now(clock);
        int resendAfterSeconds = properties.registerCodeCooldownSeconds();
        if (userRepository.findByEmail(normalizedEmail).isEmpty()) {
            int remainingCooldownSeconds = registerCodeCooldownRemainingSeconds(normalizedEmail, now);
            if (remainingCooldownSeconds <= 0) {
                registerCodeRepository.save(new RegisterCodeChallenge(
                        UUID.randomUUID().toString(),
                        normalizedEmail,
                        tokenHashingService.sha256(normalizedEmail + "\0" + properties.devRegisterCode()),
                        now.plusSeconds(properties.registerCodeTtlSeconds()),
                        null,
                        now
                ));
            } else {
                resendAfterSeconds = remainingCooldownSeconds;
            }
        }
        return new RegisterCodeDispatch(
                REGISTER_MESSAGE,
                properties.registerCodeTtlSeconds(),
                resendAfterSeconds
        );
    }

    private int registerCodeCooldownRemainingSeconds(String normalizedEmail, Instant now) {
        return registerCodeRepository.findLatestActiveByEmail(normalizedEmail)
                .filter(challenge -> challenge.activeAt(now))
                .map(challenge -> {
                    if (challenge.createdAt() == null) {
                        return 0;
                    }
                    Instant resendAt = challenge.createdAt().plusSeconds(properties.registerCodeCooldownSeconds());
                    if (!resendAt.isAfter(now)) {
                        return 0;
                    }
                    long remainingMillis = Duration.between(now, resendAt).toMillis();
                    int remainingSeconds = (int) Math.max(1, Math.ceil(remainingMillis / 1000.0));
                    return Math.min(properties.registerCodeCooldownSeconds(), remainingSeconds);
                })
                .orElse(0);
    }

    @Transactional
    public AuthSession completeRegistration(String email, String code, String password, String displayName) {
        String normalizedEmail = normalizeEmail(email);
        if (userRepository.findByEmail(normalizedEmail).isPresent()) {
            throw IdentityApplicationException.conflict("该邮箱已注册");
        }
        passwordHasher.validatePasswordPolicy(password);
        RegisterCodeChallenge challenge = registerCodeRepository.findLatestActiveByEmail(normalizedEmail)
                .filter(item -> item.activeAt(Instant.now(clock)))
                .orElseThrow(() -> IdentityApplicationException.validation("验证码已过期，请重新发送"));
        String suppliedHash = tokenHashingService.sha256(normalizedEmail + "\0" + String.valueOf(code).trim());
        if (!challenge.codeHash().equals(suppliedHash)) {
            throw IdentityApplicationException.validation("验证码错误");
        }
        IdentityUser user = createEmailUser(normalizedEmail, password, displayName);
        registerCodeRepository.consume(challenge.id());
        return issueSession(user);
    }

    @Transactional
    public AuthSession registerWithoutCode(String email, String password, String displayName) {
        String normalizedEmail = normalizeEmail(email);
        if (userRepository.findByEmail(normalizedEmail).isPresent()) {
            throw IdentityApplicationException.conflict("该邮箱已注册");
        }
        return issueSession(createEmailUser(normalizedEmail, password, displayName));
    }

    @Transactional
    public AuthSession login(String email, String password) {
        String normalizedEmail = normalizeEmail(email);
        IdentityUser user = userRepository.findByEmail(normalizedEmail)
                .filter(IdentityUser::active)
                .filter(item -> item.passwordHash() != null && passwordHasher.verify(password, item.passwordHash()))
                .orElseThrow(() -> IdentityApplicationException.unauthorized("邮箱或密码错误"));
        refreshTokenRepository.revokeAllForUser(user.id(), Instant.now(clock));
        return issueSession(user);
    }

    @Transactional
    public AuthSession loginWithWechatMiniCode(String code, String displayName) {
        String normalizedCode = String.valueOf(code == null ? "" : code).trim();
        if (normalizedCode.isBlank()) {
            throw IdentityApplicationException.validation("缺少微信登录凭证");
        }
        String openid = "wx_" + tokenHashingService.sha256(normalizedCode).substring(0, 32);
        IdentityUser user = userRepository.findByWechatOpenid(openid)
                .map(this::requireActiveWechatUser)
                .orElseGet(() -> userRepository.save(new IdentityUser(
                        "user_" + UUID.randomUUID().toString().replace("-", ""),
                        openid + "@wechat-mini.local",
                        normalizeDisplayName(displayName, "微信用户"),
                        "",
                        "",
                        false,
                        passwordHasher.hashPassword(UUID.randomUUID().toString()),
                        openid,
                        null,
                        "active",
                        null,
                        null,
                        null
                )));
        refreshTokenRepository.revokeAllForUser(user.id(), Instant.now(clock));
        return issueSession(user);
    }

    private IdentityUser requireActiveWechatUser(IdentityUser user) {
        if (!user.active()) {
            throw IdentityApplicationException.unauthorized("用户不存在或已停用");
        }
        return user;
    }

    @Transactional
    public AuthSession refresh(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw IdentityApplicationException.unauthorized("缺少刷新凭证");
        }
        TokenClaims claims = jwtTokenService.decode(refreshToken, "refresh");
        RefreshTokenSession session = refreshTokenRepository.findByTokenJti(claims.jti())
                .filter(item -> item.activeAt(Instant.now(clock)))
                .filter(item -> item.tokenHash().equals(tokenHashingService.sha256(refreshToken)))
                .orElseThrow(() -> IdentityApplicationException.unauthorized("刷新凭证已失效"));
        IdentityUser user = userRepository.findById(session.userId())
                .filter(IdentityUser::active)
                .orElseThrow(() -> IdentityApplicationException.unauthorized("用户不存在或已停用"));
        refreshTokenRepository.revokeByTokenJti(session.tokenJti(), Instant.now(clock));
        return issueSession(user);
    }

    @Transactional
    public void logout(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            return;
        }
        try {
            TokenClaims claims = jwtTokenService.decode(refreshToken, "refresh");
            if (claims.jti() != null && !claims.jti().isBlank()) {
                refreshTokenRepository.revokeByTokenJti(claims.jti(), Instant.now(clock));
            }
        } catch (IdentityApplicationException ignored) {
            // Logout remains idempotent even with an expired or malformed refresh token.
        }
    }

    @Transactional
    public AuthSession changePassword(String userId, String currentPassword, String newPassword) {
        IdentityUser user = userRepository.findById(userId)
                .filter(IdentityUser::active)
                .orElseThrow(() -> IdentityApplicationException.unauthorized("用户不存在或已停用"));
        if (user.passwordHash() == null || !passwordHasher.verify(currentPassword, user.passwordHash())) {
            throw IdentityApplicationException.unauthorized("当前密码不正确");
        }
        if (String.valueOf(currentPassword).equals(String.valueOf(newPassword))) {
            throw IdentityApplicationException.validation("新密码不能与当前密码相同");
        }
        passwordHasher.validatePasswordPolicy(newPassword);
        IdentityUser updated = userRepository.save(new IdentityUser(
                user.id(),
                user.email(),
                user.displayName(),
                user.agentStyleName(),
                user.agentStylePrompt(),
                user.onboardingCompleted(),
                passwordHasher.hashPassword(newPassword),
                user.wechatOpenid(),
                user.wechatUnionid(),
                user.status(),
                user.lastLoginAt(),
                user.createdAt(),
                user.updatedAt()
        ));
        refreshTokenRepository.revokeAllForUser(user.id(), Instant.now(clock));
        return issueSession(updated);
    }

    @Transactional(readOnly = true)
    public AuthUserView authenticateAccessToken(String accessToken) {
        TokenClaims claims = jwtTokenService.decode(accessToken, "access");
        IdentityUser user = userRepository.findById(claims.subject())
                .filter(IdentityUser::active)
                .orElseThrow(() -> IdentityApplicationException.unauthorized("用户不存在或已停用"));
        return toView(user);
    }

    @Transactional(readOnly = true)
    public AuthUserView findUser(String userId) {
        return userRepository.findById(userId)
                .filter(IdentityUser::active)
                .map(this::toView)
                .orElseThrow(() -> IdentityApplicationException.unauthorized("用户不存在或已停用"));
    }

    @Transactional(readOnly = true)
    public UserProfileView getProfile(String userId) {
        return userRepository.findById(userId)
                .filter(IdentityUser::active)
                .map(this::toProfileView)
                .orElseThrow(() -> IdentityApplicationException.unauthorized("用户不存在或已停用"));
    }

    @Transactional
    public UserProfileView updateProfile(String userId, UserProfileUpdate update) {
        IdentityUser user = userRepository.findById(userId)
                .filter(IdentityUser::active)
                .orElseThrow(() -> IdentityApplicationException.unauthorized("用户不存在或已停用"));
        IdentityUser saved = userRepository.save(new IdentityUser(
                user.id(),
                user.email(),
                normalizeDisplayNameUpdate(update.displayName(), user.displayName()),
                normalizeOptionalText(update.agentStyleName(), user.agentStyleName(), 120),
                normalizeOptionalText(update.agentStylePrompt(), user.agentStylePrompt(), 4000),
                update.onboardingCompleted() == null ? user.onboardingCompleted() : update.onboardingCompleted(),
                user.passwordHash(),
                user.wechatOpenid(),
                user.wechatUnionid(),
                user.status(),
                user.lastLoginAt(),
                user.createdAt(),
                user.updatedAt()
        ));
        return toProfileView(saved);
    }

    private IdentityUser createEmailUser(String normalizedEmail, String password, String displayName) {
        return userRepository.save(new IdentityUser(
                "user_" + UUID.randomUUID().toString().replace("-", ""),
                normalizedEmail,
                normalizeDisplayName(displayName, normalizedEmail.substring(0, normalizedEmail.indexOf("@"))),
                "",
                "",
                false,
                passwordHasher.hashPassword(password),
                null,
                null,
                "active",
                null,
                null,
                null
        ));
    }

    private AuthSession issueSession(IdentityUser user) {
        JwtTokenService.IssuedToken accessToken = jwtTokenService.createAccessToken(user.id(), user.email());
        JwtTokenService.IssuedToken refreshToken = jwtTokenService.createRefreshToken(user.id(), user.email());
        refreshTokenRepository.save(new RefreshTokenSession(
                refreshToken.jti(),
                user.id(),
                tokenHashingService.sha256(refreshToken.value()),
                refreshToken.expiresAt(),
                null,
                null
        ));
        userRepository.touchLastLogin(user.id());
        return new AuthSession(
                toView(user),
                accessToken.value(),
                refreshToken.value(),
                properties.accessTokenMinutes() * 60
        );
    }

    private AuthUserView toView(IdentityUser user) {
        return new AuthUserView(user.id(), user.email(), user.displayName(), user.status());
    }

    private UserProfileView toProfileView(IdentityUser user) {
        return new UserProfileView(
                user.id(),
                normalizeDisplayName(user.displayName(), "学习者"),
                String.valueOf(user.agentStyleName() == null ? "" : user.agentStyleName()),
                String.valueOf(user.agentStylePrompt() == null ? "" : user.agentStylePrompt()),
                user.onboardingCompleted()
        );
    }

    private String normalizeEmail(String email) {
        String normalized = String.valueOf(email == null ? "" : email).trim().toLowerCase(Locale.ROOT);
        if (normalized.isBlank() || !normalized.contains("@")) {
            throw IdentityApplicationException.validation("邮箱格式不正确");
        }
        return normalized;
    }

    private String normalizeDisplayName(String displayName, String fallback) {
        String normalized = String.valueOf(displayName == null ? "" : displayName).trim();
        return normalized.isBlank() ? fallback : normalized;
    }

    private String normalizeOptionalText(String value, String fallback, int maxLength) {
        if (value == null) {
            return fallback == null ? "" : fallback;
        }
        String normalized = value.trim();
        if (normalized.length() > maxLength) {
            return normalized.substring(0, maxLength);
        }
        return normalized;
    }

    private String normalizeDisplayNameUpdate(String value, String fallback) {
        return normalizeOptionalText(normalizeDisplayName(value, fallback), fallback, 120);
    }
}

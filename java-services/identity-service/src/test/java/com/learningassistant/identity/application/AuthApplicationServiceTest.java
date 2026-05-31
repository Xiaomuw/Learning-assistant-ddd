package com.learningassistant.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.identity.domain.IdentityUser;
import com.learningassistant.identity.domain.IdentityUserRepository;
import com.learningassistant.identity.domain.RefreshTokenRepository;
import com.learningassistant.identity.domain.RefreshTokenSession;
import com.learningassistant.identity.domain.RegisterCodeChallenge;
import com.learningassistant.identity.domain.RegisterCodeRepository;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AuthApplicationServiceTest {
    private InMemoryIdentityUserRepository userRepository;
    private InMemoryRefreshTokenRepository refreshTokenRepository;
    private InMemoryRegisterCodeRepository registerCodeRepository;
    private AuthApplicationService service;

    @BeforeEach
    void setUp() {
        AuthApplicationProperties properties = new AuthApplicationProperties(
                "test-secret-key-for-java-identity-service",
                15,
                7,
                600,
                60,
                false,
                "123456"
        );
        TokenHashingService tokenHashingService = new TokenHashingService();
        userRepository = new InMemoryIdentityUserRepository();
        refreshTokenRepository = new InMemoryRefreshTokenRepository();
        registerCodeRepository = new InMemoryRegisterCodeRepository();
        service = new AuthApplicationService(
                userRepository,
                refreshTokenRepository,
                registerCodeRepository,
                new PasswordHasher(),
                new JwtTokenService(properties, new ObjectMapper()),
                tokenHashingService,
                properties
        );
    }

    @Test
    void completeRegistrationIssuesCookieSessionAndAuthenticatesAccessToken() {
        service.sendRegisterCode("User@Example.com");

        AuthSession session = service.completeRegistration("user@example.com", "123456", "StrongerPass123", "小木");
        AuthUserView authenticated = service.authenticateAccessToken(session.accessToken());

        assertThat(session.user().email()).isEqualTo("user@example.com");
        assertThat(session.user().displayName()).isEqualTo("小木");
        assertThat(session.refreshToken()).isNotBlank();
        assertThat(authenticated.id()).isEqualTo(session.user().id());
        assertThat(registerCodeRepository.findLatestActiveByEmail("user@example.com")).isEmpty();
    }

    @Test
    void sendRegisterCodeDoesNotCreateAnotherChallengeDuringCooldown() {
        RegisterCodeDispatch first = service.sendRegisterCode("User@Example.com");
        registerCodeRepository.ageLatestChallenge("user@example.com", 30);

        RegisterCodeDispatch retry = service.sendRegisterCode("user@example.com");

        assertThat(first.resendAfterSeconds()).isEqualTo(60);
        assertThat(retry.resendAfterSeconds()).isBetween(1, 59);
        assertThat(registerCodeRepository.challengeCountForEmail("user@example.com")).isEqualTo(1);
    }

    @Test
    void loginRejectsInvalidPasswordAndAcceptsStoredPassword() {
        service.sendRegisterCode("user@example.com");
        service.completeRegistration("user@example.com", "123456", "StrongerPass123", null);

        assertThatThrownBy(() -> service.login("user@example.com", "wrong-password"))
                .isInstanceOf(IdentityApplicationException.class)
                .hasMessageContaining("邮箱或密码错误");

        AuthSession session = service.login("user@example.com", "StrongerPass123");

        assertThat(session.user().email()).isEqualTo("user@example.com");
        assertThat(refreshTokenRepository.activeCountForUser(session.user().id())).isEqualTo(1);
    }

    @Test
    void refreshRotatesRefreshTokenAndRejectsReusedToken() {
        service.sendRegisterCode("user@example.com");
        AuthSession session = service.completeRegistration("user@example.com", "123456", "StrongerPass123", null);

        AuthSession refreshed = service.refresh(session.refreshToken());

        assertThat(refreshed.user().id()).isEqualTo(session.user().id());
        assertThat(refreshed.refreshToken()).isNotEqualTo(session.refreshToken());
        assertThatThrownBy(() -> service.refresh(session.refreshToken()))
                .isInstanceOf(IdentityApplicationException.class)
                .hasMessageContaining("刷新凭证已失效");
    }

    @Test
    void changePasswordRejectsWeakNewPasswordBeforeRotatingSession() {
        service.sendRegisterCode("user@example.com");
        AuthSession session = service.completeRegistration("user@example.com", "123456", "StrongerPass123", null);

        assertThatThrownBy(() -> service.changePassword(session.user().id(), "StrongerPass123", "12345678"))
                .isInstanceOf(IdentityApplicationException.class)
                .hasMessageContaining("密码过于常见");

        assertThat(refreshTokenRepository.activeCountForUser(session.user().id())).isEqualTo(1);
        assertThat(service.login("user@example.com", "StrongerPass123").user().id()).isEqualTo(session.user().id());
    }

    @Test
    void wechatMiniLoginReturnsBearerCompatibleTokenSession() {
        AuthSession first = service.loginWithWechatMiniCode("wx-code-1", "微信同学");
        AuthSession second = service.loginWithWechatMiniCode("wx-code-1", "ignored");

        assertThat(first.user().id()).isEqualTo(second.user().id());
        assertThat(first.user().email()).endsWith("@wechat-mini.local");
        assertThat(service.authenticateAccessToken(second.accessToken()).id()).isEqualTo(second.user().id());
    }

    @Test
    void wechatMiniLoginRejectsInactiveExistingOpenidUser() {
        AuthSession session = service.loginWithWechatMiniCode("wx-code-disabled", "微信同学");
        IdentityUser user = userRepository.findById(session.user().id()).orElseThrow();
        userRepository.save(new IdentityUser(
                user.id(),
                user.email(),
                user.displayName(),
                user.agentStyleName(),
                user.agentStylePrompt(),
                user.onboardingCompleted(),
                user.passwordHash(),
                user.wechatOpenid(),
                user.wechatUnionid(),
                "disabled",
                user.lastLoginAt(),
                user.createdAt(),
                user.updatedAt()
        ));

        assertThatThrownBy(() -> service.loginWithWechatMiniCode("wx-code-disabled", "微信同学"))
                .isInstanceOf(IdentityApplicationException.class)
                .hasMessageContaining("用户不存在或已停用");
        assertThat(refreshTokenRepository.activeCountForUser(user.id())).isEqualTo(1);
    }

    @Test
    void profileCanBeReadAndUpdatedWithoutChangingAuthenticationIdentity() {
        service.sendRegisterCode("user@example.com");
        AuthSession session = service.completeRegistration("user@example.com", "123456", "StrongerPass123", "小木");

        UserProfileView updated = service.updateProfile(session.user().id(), new UserProfileUpdate(
                "小木同学",
                "苏格拉底式教练",
                "多问问题，少直接给答案。",
                true
        ));
        UserProfileView loaded = service.getProfile(session.user().id());

        assertThat(updated.displayName()).isEqualTo("小木同学");
        assertThat(loaded.agentStyleName()).isEqualTo("苏格拉底式教练");
        assertThat(loaded.agentStylePrompt()).isEqualTo("多问问题，少直接给答案。");
        assertThat(loaded.onboardingCompleted()).isTrue();
        assertThat(service.authenticateAccessToken(session.accessToken()).displayName()).isEqualTo("小木同学");
    }

    private static final class InMemoryIdentityUserRepository implements IdentityUserRepository {
        private final Map<String, IdentityUser> users = new LinkedHashMap<>();

        @Override
        public Optional<IdentityUser> findById(String id) {
            return Optional.ofNullable(users.get(id));
        }

        @Override
        public Optional<IdentityUser> findByEmail(String email) {
            return users.values().stream().filter(user -> user.email().equals(email)).findFirst();
        }

        @Override
        public Optional<IdentityUser> findByWechatOpenid(String openid) {
            return users.values().stream().filter(user -> openid.equals(user.wechatOpenid())).findFirst();
        }

        @Override
        public IdentityUser save(IdentityUser user) {
            IdentityUser saved = new IdentityUser(
                    user.id(),
                    user.email(),
                    user.displayName(),
                    user.agentStyleName(),
                    user.agentStylePrompt(),
                    user.onboardingCompleted(),
                    user.passwordHash(),
                    user.wechatOpenid(),
                    user.wechatUnionid(),
                    user.status(),
                    user.lastLoginAt(),
                    user.createdAt() == null ? Instant.now() : user.createdAt(),
                    Instant.now()
            );
            users.put(saved.id(), saved);
            return saved;
        }

        @Override
        public void touchLastLogin(String userId) {
            IdentityUser user = users.get(userId);
            users.put(userId, new IdentityUser(
                    user.id(),
                    user.email(),
                    user.displayName(),
                    user.agentStyleName(),
                    user.agentStylePrompt(),
                    user.onboardingCompleted(),
                    user.passwordHash(),
                    user.wechatOpenid(),
                    user.wechatUnionid(),
                    user.status(),
                    Instant.now(),
                    user.createdAt(),
                    Instant.now()
            ));
        }
    }

    private static final class InMemoryRefreshTokenRepository implements RefreshTokenRepository {
        private final Map<String, RefreshTokenSession> sessions = new LinkedHashMap<>();

        @Override
        public void save(RefreshTokenSession session) {
            RefreshTokenSession saved = new RefreshTokenSession(
                    session.tokenJti(),
                    session.userId(),
                    session.tokenHash(),
                    session.expiresAt(),
                    session.revokedAt(),
                    session.createdAt() == null ? Instant.now() : session.createdAt()
            );
            sessions.put(saved.tokenJti(), saved);
        }

        @Override
        public Optional<RefreshTokenSession> findByTokenJti(String tokenJti) {
            return Optional.ofNullable(sessions.get(tokenJti));
        }

        @Override
        public void revokeByTokenJti(String tokenJti, Instant revokedAt) {
            RefreshTokenSession session = sessions.get(tokenJti);
            if (session != null) {
                sessions.put(tokenJti, revoke(session, revokedAt));
            }
        }

        @Override
        public void revokeAllForUser(String userId, Instant revokedAt) {
            sessions.replaceAll((ignored, session) -> session.userId().equals(userId) && session.revokedAt() == null
                    ? revoke(session, revokedAt)
                    : session);
        }

        int activeCountForUser(String userId) {
            return (int) sessions.values().stream()
                    .filter(session -> session.userId().equals(userId))
                    .filter(session -> session.revokedAt() == null)
                    .count();
        }

        private RefreshTokenSession revoke(RefreshTokenSession session, Instant revokedAt) {
            return new RefreshTokenSession(
                    session.tokenJti(),
                    session.userId(),
                    session.tokenHash(),
                    session.expiresAt(),
                    revokedAt,
                    session.createdAt()
            );
        }
    }

    private static final class InMemoryRegisterCodeRepository implements RegisterCodeRepository {
        private final Map<String, RegisterCodeChallenge> challenges = new LinkedHashMap<>();

        @Override
        public void save(RegisterCodeChallenge challenge) {
            challenges.put(challenge.id(), new RegisterCodeChallenge(
                    challenge.id(),
                    challenge.email(),
                    challenge.codeHash(),
                    challenge.expiresAt(),
                    challenge.consumedAt(),
                    challenge.createdAt() == null ? Instant.now() : challenge.createdAt()
            ));
        }

        int challengeCountForEmail(String email) {
            return (int) challenges.values().stream()
                    .filter(challenge -> challenge.email().equals(email))
                    .count();
        }

        void ageLatestChallenge(String email, long seconds) {
            findLatestActiveByEmail(email).ifPresent(challenge -> challenges.put(challenge.id(), new RegisterCodeChallenge(
                    challenge.id(),
                    challenge.email(),
                    challenge.codeHash(),
                    challenge.expiresAt(),
                    challenge.consumedAt(),
                    challenge.createdAt().minusSeconds(seconds)
            )));
        }

        @Override
        public Optional<RegisterCodeChallenge> findLatestActiveByEmail(String email) {
            return challenges.values().stream()
                    .filter(challenge -> challenge.email().equals(email))
                    .filter(challenge -> challenge.consumedAt() == null)
                    .max(Comparator.comparing(RegisterCodeChallenge::createdAt));
        }

        @Override
        public void consume(String id) {
            RegisterCodeChallenge challenge = challenges.get(id);
            challenges.put(id, new RegisterCodeChallenge(
                    challenge.id(),
                    challenge.email(),
                    challenge.codeHash(),
                    challenge.expiresAt(),
                    Instant.now(),
                    challenge.createdAt()
            ));
        }
    }
}

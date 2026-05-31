package com.learningassistant.identity.interfaces.api;

import com.learningassistant.contracts.generated.Contracts.AuthEnvelope;
import com.learningassistant.contracts.generated.Contracts.AuthTokenEnvelope;
import com.learningassistant.contracts.generated.Contracts.ChangePasswordRequest;
import com.learningassistant.contracts.generated.Contracts.LegacyRegisterRequest;
import com.learningassistant.contracts.generated.Contracts.LoginRequest;
import com.learningassistant.contracts.generated.Contracts.MessageResponse;
import com.learningassistant.contracts.generated.Contracts.RefreshTokenRequest;
import com.learningassistant.contracts.generated.Contracts.RegisterCompleteRequest;
import com.learningassistant.contracts.generated.Contracts.SendRegisterCodeRequest;
import com.learningassistant.contracts.generated.Contracts.SendRegisterCodeResponse;
import com.learningassistant.contracts.generated.Contracts.WechatMiniLoginRequest;
import com.learningassistant.contracts.generated.Contracts.WechatMiniLogoutRequest;
import com.learningassistant.identity.application.AuthApplicationService;
import com.learningassistant.identity.application.AuthSession;
import com.learningassistant.identity.application.AuthUserView;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthApplicationService authApplicationService;
    private final AuthCookieWriter authCookieWriter;
    private final AuthenticatedUserResolver authenticatedUserResolver;

    public AuthController(
            AuthApplicationService authApplicationService,
            AuthCookieWriter authCookieWriter,
            AuthenticatedUserResolver authenticatedUserResolver
    ) {
        this.authApplicationService = authApplicationService;
        this.authCookieWriter = authCookieWriter;
        this.authenticatedUserResolver = authenticatedUserResolver;
    }

    @PostMapping("/register/send-code")
    public SendRegisterCodeResponse sendRegisterCode(@RequestBody SendRegisterCodeRequest request) {
        return IdentityContractMapper.sendRegisterCodeResponse(
                authApplicationService.sendRegisterCode(request.email())
        );
    }

    @PostMapping("/register/complete")
    @ResponseStatus(HttpStatus.CREATED)
    public AuthEnvelope completeRegister(
            @RequestBody RegisterCompleteRequest request,
            HttpServletResponse response
    ) {
        AuthSession session = authApplicationService.completeRegistration(
                request.email(),
                request.code(),
                request.password(),
                request.displayName()
        );
        authCookieWriter.setAuthCookies(response, session.accessToken(), session.refreshToken());
        return IdentityContractMapper.cookieSession(session);
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public AuthEnvelope legacyRegister(
            @RequestBody LegacyRegisterRequest request,
            HttpServletResponse response
    ) {
        AuthSession session;
        String code = text(request.code());
        if (code.isBlank()) {
            session = authApplicationService.registerWithoutCode(
                    request.email(),
                    request.password(),
                    request.displayName()
            );
        } else {
            session = authApplicationService.completeRegistration(
                    request.email(),
                    code,
                    request.password(),
                    request.displayName()
            );
        }
        authCookieWriter.setAuthCookies(response, session.accessToken(), session.refreshToken());
        return IdentityContractMapper.cookieSession(session);
    }

    @PostMapping("/login")
    public AuthEnvelope login(@RequestBody LoginRequest request, HttpServletResponse response) {
        AuthSession session = authApplicationService.login(request.email(), request.password());
        authCookieWriter.setAuthCookies(response, session.accessToken(), session.refreshToken());
        return IdentityContractMapper.cookieSession(session);
    }

    @PostMapping("/refresh")
    public AuthEnvelope refresh(
            @CookieValue(name = AuthCookieWriter.REFRESH_COOKIE_NAME, required = false) String refreshToken,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            HttpServletResponse response
    ) {
        boolean bearerCredential = usesBearerRefreshCredential(refreshToken, authorization);
        AuthSession session = authApplicationService.refresh(refreshCredential(refreshToken, authorization));
        authCookieWriter.setAuthCookies(response, session.accessToken(), session.refreshToken());
        if (bearerCredential) {
            return IdentityContractMapper.bearerCookieSession(session);
        }
        return IdentityContractMapper.cookieSession(session);
    }

    @PostMapping("/logout")
    public MessageResponse logout(
            @CookieValue(name = AuthCookieWriter.REFRESH_COOKIE_NAME, required = false) String refreshToken,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            HttpServletResponse response
    ) {
        authApplicationService.logout(refreshCredential(refreshToken, authorization));
        authCookieWriter.clearAuthCookies(response);
        return IdentityContractMapper.message("已退出登录");
    }

    @PostMapping("/change-password")
    public AuthEnvelope changePassword(
            @RequestBody ChangePasswordRequest request,
            HttpServletRequest servletRequest,
            HttpServletResponse response
    ) {
        AuthUserView currentUser = authenticatedUserResolver.requireCurrentUser(servletRequest);
        AuthSession session = authApplicationService.changePassword(
                currentUser.id(),
                IdentityContractMapper.effectiveCurrentPassword(request),
                request.newPassword()
        );
        authCookieWriter.setAuthCookies(response, session.accessToken(), session.refreshToken());
        return IdentityContractMapper.cookieSession(session);
    }

    @GetMapping("/me")
    public AuthEnvelope me(HttpServletRequest request) {
        return IdentityContractMapper.currentUser(authenticatedUserResolver.requireCurrentUser(request));
    }

    @PostMapping("/wechat-mini/login")
    public AuthTokenEnvelope wechatMiniLogin(@RequestBody WechatMiniLoginRequest request) {
        return IdentityContractMapper.tokenSession(
                authApplicationService.loginWithWechatMiniCode(request.code(), request.displayName())
        );
    }

    @PostMapping("/wechat-mini/refresh")
    public AuthTokenEnvelope wechatMiniRefresh(@RequestBody RefreshTokenRequest request) {
        return IdentityContractMapper.tokenSession(authApplicationService.refresh(request.refreshToken()));
    }

    @PostMapping("/wechat-mini/logout")
    public MessageResponse wechatMiniLogout(@RequestBody(required = false) WechatMiniLogoutRequest request) {
        authApplicationService.logout(request == null ? null : request.refreshToken());
        return IdentityContractMapper.message("已退出登录");
    }

    private String text(Object value) {
        return String.valueOf(value == null ? "" : value).trim();
    }

    private String refreshCredential(String refreshToken, String authorization) {
        String cookieRefreshToken = text(refreshToken);
        if (!cookieRefreshToken.isBlank()) {
            return cookieRefreshToken;
        }
        return bearerToken(authorization);
    }

    private boolean usesBearerRefreshCredential(String refreshToken, String authorization) {
        return text(refreshToken).isBlank() && bearerToken(authorization) != null;
    }

    private String bearerToken(String authorization) {
        String normalized = text(authorization);
        if (!normalized.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        String token = normalized.substring(7).trim();
        return token.isBlank() ? null : token;
    }
}

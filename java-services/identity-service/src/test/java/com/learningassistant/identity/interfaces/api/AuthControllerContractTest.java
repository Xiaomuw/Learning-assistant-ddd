package com.learningassistant.identity.interfaces.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.contracts.generated.Contracts.AuthEnvelope;
import com.learningassistant.contracts.generated.Contracts.ChangePasswordRequest;
import com.learningassistant.contracts.generated.Contracts.LegacyRegisterRequest;
import com.learningassistant.contracts.generated.Contracts.LoginRequest;
import com.learningassistant.contracts.generated.Contracts.MessageResponse;
import com.learningassistant.contracts.generated.Contracts.RefreshTokenRequest;
import com.learningassistant.contracts.generated.Contracts.RegisterCompleteRequest;
import com.learningassistant.contracts.generated.Contracts.SendRegisterCodeRequest;
import com.learningassistant.contracts.generated.Contracts.WechatMiniLoginRequest;
import com.learningassistant.contracts.generated.Contracts.WechatMiniLogoutRequest;
import com.learningassistant.identity.application.AuthApplicationService;
import com.learningassistant.identity.application.AuthSession;
import com.learningassistant.identity.application.AuthUserView;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.lang.reflect.Method;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;

class AuthControllerContractTest {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void publicAuthRoutesStayAlignedWithGeneratedOpenApiOperations() throws Exception {
        assertRoute(
                AuthController.class.getMethod("sendRegisterCode", SendRegisterCodeRequest.class),
                Contracts.PublicApiOperations.SEND_REGISTER_CODE
        );

        Method completeRegister = AuthController.class.getMethod(
                "completeRegister",
                RegisterCompleteRequest.class,
                HttpServletResponse.class
        );
        assertRoute(completeRegister, Contracts.PublicApiOperations.COMPLETE_REGISTER);
        assertResponseStatus(completeRegister, Contracts.PublicApiOperations.COMPLETE_REGISTER, HttpStatus.CREATED);

        Method legacyRegister = AuthController.class.getMethod(
                "legacyRegister",
                LegacyRegisterRequest.class,
                HttpServletResponse.class
        );
        assertRoute(legacyRegister, Contracts.PublicApiOperations.LEGACY_REGISTER);
        assertResponseStatus(legacyRegister, Contracts.PublicApiOperations.LEGACY_REGISTER, HttpStatus.CREATED);

        assertRoute(
                AuthController.class.getMethod("login", LoginRequest.class, HttpServletResponse.class),
                Contracts.PublicApiOperations.LOGIN
        );
        assertRoute(
                AuthController.class.getMethod("refresh", String.class, String.class, HttpServletResponse.class),
                Contracts.PublicApiOperations.REFRESH
        );
        assertRoute(
                AuthController.class.getMethod("logout", String.class, String.class, HttpServletResponse.class),
                Contracts.PublicApiOperations.LOGOUT
        );
        assertRoute(
                AuthController.class.getMethod(
                        "changePassword",
                        ChangePasswordRequest.class,
                        HttpServletRequest.class,
                        HttpServletResponse.class
                ),
                Contracts.PublicApiOperations.CHANGE_PASSWORD
        );
        assertRoute(
                AuthController.class.getMethod("me", HttpServletRequest.class),
                Contracts.PublicApiOperations.ME
        );
        assertRoute(
                AuthController.class.getMethod("wechatMiniLogin", WechatMiniLoginRequest.class),
                Contracts.PublicApiOperations.WECHAT_MINI_LOGIN
        );
        assertRoute(
                AuthController.class.getMethod("wechatMiniRefresh", RefreshTokenRequest.class),
                Contracts.PublicApiOperations.WECHAT_MINI_REFRESH
        );
        assertRoute(
                AuthController.class.getMethod("wechatMiniLogout", WechatMiniLogoutRequest.class),
                Contracts.PublicApiOperations.WECHAT_MINI_LOGOUT
        );
    }

    @Test
    void completeRegisterUsesGeneratedRequestContractWithDisplayNameCompatibility() throws Exception {
        AuthApplicationService service = mock(AuthApplicationService.class);
        AuthCookieWriter cookieWriter = mock(AuthCookieWriter.class);
        AuthenticatedUserResolver resolver = mock(AuthenticatedUserResolver.class);
        AuthController controller = new AuthController(service, cookieWriter, resolver);
        RegisterCompleteRequest request = objectMapper.readValue("""
                {
                  "email": "u@example.com",
                  "code": "123456",
                  "password": "StrongerPass123",
                  "display_name": "鉴权用户"
                }
                """, RegisterCompleteRequest.class);
        AuthSession session = session("u1", "u@example.com", "鉴权用户");
        when(service.completeRegistration("u@example.com", "123456", "StrongerPass123", "鉴权用户"))
                .thenReturn(session);
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();

        AuthEnvelope response = controller.completeRegister(request, servletResponse);

        assertThat(response.accessToken()).isNull();
        assertThat(response.refreshToken()).isNull();
        assertThat(response.user().id()).isEqualTo("u1");
        assertThat(response.user().displayName()).isEqualTo("鉴权用户");
        verify(cookieWriter).setAuthCookies(servletResponse, "access-token", "refresh-token");
    }

    @Test
    void legacyRegisterAcceptsFastApiCodeBodyWhenPresent() throws Exception {
        AuthApplicationService service = mock(AuthApplicationService.class);
        AuthCookieWriter cookieWriter = mock(AuthCookieWriter.class);
        AuthenticatedUserResolver resolver = mock(AuthenticatedUserResolver.class);
        AuthController controller = new AuthController(service, cookieWriter, resolver);
        LegacyRegisterRequest request = objectMapper.readValue("""
                {
                  "email": "u@example.com",
                  "code": "654321",
                  "password": "StrongerPass123",
                  "display_name": "验证码用户"
                }
                """, LegacyRegisterRequest.class);
        AuthSession session = session("u2", "u@example.com", "验证码用户");
        when(service.completeRegistration("u@example.com", "654321", "StrongerPass123", "验证码用户"))
                .thenReturn(session);
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();

        AuthEnvelope response = controller.legacyRegister(request, servletResponse);

        assertThat(response.user().id()).isEqualTo("u2");
        assertThat(response.user().displayName()).isEqualTo("验证码用户");
        verify(service).completeRegistration("u@example.com", "654321", "StrongerPass123", "验证码用户");
        verify(cookieWriter).setAuthCookies(servletResponse, "access-token", "refresh-token");
    }

    @Test
    void legacyRegisterWithoutCodeKeepsNoCodeFallbackForCutoverSmoke() throws Exception {
        AuthApplicationService service = mock(AuthApplicationService.class);
        AuthCookieWriter cookieWriter = mock(AuthCookieWriter.class);
        AuthenticatedUserResolver resolver = mock(AuthenticatedUserResolver.class);
        AuthController controller = new AuthController(service, cookieWriter, resolver);
        LegacyRegisterRequest request = objectMapper.readValue("""
                {
                  "email": "u@example.com",
                  "password": "StrongerPass123",
                  "display_name": "无验证码用户"
                }
                """, LegacyRegisterRequest.class);
        AuthSession session = session("u3", "u@example.com", "无验证码用户");
        when(service.registerWithoutCode("u@example.com", "StrongerPass123", "无验证码用户"))
                .thenReturn(session);
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();

        AuthEnvelope response = controller.legacyRegister(request, servletResponse);

        assertThat(response.user().id()).isEqualTo("u3");
        assertThat(response.user().displayName()).isEqualTo("无验证码用户");
        verify(service).registerWithoutCode("u@example.com", "StrongerPass123", "无验证码用户");
        verify(cookieWriter).setAuthCookies(servletResponse, "access-token", "refresh-token");
    }

    @Test
    void changePasswordAcceptsCurrentPasswordAliasFromGeneratedContract() throws Exception {
        AuthApplicationService service = mock(AuthApplicationService.class);
        AuthCookieWriter cookieWriter = mock(AuthCookieWriter.class);
        AuthenticatedUserResolver resolver = mock(AuthenticatedUserResolver.class);
        AuthController controller = new AuthController(service, cookieWriter, resolver);
        ChangePasswordRequest request = objectMapper.readValue("""
                {
                  "current_password": "StrongerPass123",
                  "new_password": "BetterPass456"
                }
                """, ChangePasswordRequest.class);
        MockHttpServletRequest servletRequest = new MockHttpServletRequest();
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();
        when(resolver.requireCurrentUser(servletRequest))
                .thenReturn(new AuthUserView("u1", "u@example.com", "鉴权用户", Contracts.UserStatuses.ACTIVE));
        AuthSession session = session("u1", "u@example.com", "鉴权用户");
        when(service.changePassword("u1", "StrongerPass123", "BetterPass456")).thenReturn(session);

        AuthEnvelope response = controller.changePassword(request, servletRequest, servletResponse);

        assertThat(response.user().email()).isEqualTo("u@example.com");
        verify(service).changePassword("u1", "StrongerPass123", "BetterPass456");
        verify(cookieWriter).setAuthCookies(servletResponse, "access-token", "refresh-token");
    }

    @Test
    void refreshAcceptsBearerRefreshTokenWhenCookieIsAbsent() {
        AuthApplicationService service = mock(AuthApplicationService.class);
        AuthCookieWriter cookieWriter = mock(AuthCookieWriter.class);
        AuthenticatedUserResolver resolver = mock(AuthenticatedUserResolver.class);
        AuthController controller = new AuthController(service, cookieWriter, resolver);
        AuthSession session = session("u1", "u@example.com", "鉴权用户");
        when(service.refresh("bearer-refresh-token")).thenReturn(session);
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();

        AuthEnvelope response = controller.refresh(null, "Bearer bearer-refresh-token", servletResponse);

        assertThat(response.user().id()).isEqualTo("u1");
        assertThat(response.accessToken()).isEqualTo("access-token");
        assertThat(response.refreshToken()).isEqualTo("refresh-token");
        verify(service).refresh("bearer-refresh-token");
        verify(cookieWriter).setAuthCookies(servletResponse, "access-token", "refresh-token");
    }

    @Test
    void refreshWithCookieKeepsCookieOnlyResponseEnvelope() {
        AuthApplicationService service = mock(AuthApplicationService.class);
        AuthCookieWriter cookieWriter = mock(AuthCookieWriter.class);
        AuthenticatedUserResolver resolver = mock(AuthenticatedUserResolver.class);
        AuthController controller = new AuthController(service, cookieWriter, resolver);
        AuthSession session = session("u1", "u@example.com", "鉴权用户");
        when(service.refresh("cookie-refresh-token")).thenReturn(session);
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();

        AuthEnvelope response = controller.refresh("cookie-refresh-token", "Bearer bearer-refresh-token", servletResponse);

        assertThat(response.user().id()).isEqualTo("u1");
        assertThat(response.accessToken()).isNull();
        assertThat(response.refreshToken()).isNull();
        verify(service).refresh("cookie-refresh-token");
        verify(cookieWriter).setAuthCookies(servletResponse, "access-token", "refresh-token");
    }

    @Test
    void logoutAcceptsBearerRefreshTokenWhenCookieIsAbsent() {
        AuthApplicationService service = mock(AuthApplicationService.class);
        AuthCookieWriter cookieWriter = mock(AuthCookieWriter.class);
        AuthenticatedUserResolver resolver = mock(AuthenticatedUserResolver.class);
        AuthController controller = new AuthController(service, cookieWriter, resolver);
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();

        MessageResponse response = controller.logout(null, "Bearer bearer-refresh-token", servletResponse);

        assertThat(response.message()).isEqualTo("已退出登录");
        verify(service).logout("bearer-refresh-token");
        verify(cookieWriter).clearAuthCookies(servletResponse);
    }

    @Test
    void wechatMiniLogoutAcceptsFastApiOptionalRefreshTokenBody() throws Exception {
        AuthApplicationService service = mock(AuthApplicationService.class);
        AuthCookieWriter cookieWriter = mock(AuthCookieWriter.class);
        AuthenticatedUserResolver resolver = mock(AuthenticatedUserResolver.class);
        AuthController controller = new AuthController(service, cookieWriter, resolver);
        WechatMiniLogoutRequest request = objectMapper.readValue("{}", WechatMiniLogoutRequest.class);

        MessageResponse response = controller.wechatMiniLogout(request);

        assertThat(response.message()).isEqualTo("已退出登录");
        verify(service).logout(null);
    }

    @Test
    void wechatMiniLogoutStillRevokesRefreshTokenWhenPresent() throws Exception {
        AuthApplicationService service = mock(AuthApplicationService.class);
        AuthCookieWriter cookieWriter = mock(AuthCookieWriter.class);
        AuthenticatedUserResolver resolver = mock(AuthenticatedUserResolver.class);
        AuthController controller = new AuthController(service, cookieWriter, resolver);
        WechatMiniLogoutRequest request = objectMapper.readValue("""
                {
                  "refresh_token": "refresh-token"
                }
                """, WechatMiniLogoutRequest.class);

        MessageResponse response = controller.wechatMiniLogout(request);

        assertThat(response.message()).isEqualTo("已退出登录");
        verify(service).logout("refresh-token");
    }

    private static AuthSession session(String userId, String email, String displayName) {
        return new AuthSession(
                new AuthUserView(userId, email, displayName, Contracts.UserStatuses.ACTIVE),
                "access-token",
                "refresh-token",
                900
        );
    }

    private void assertRoute(Method method, Contracts.ApiOperation operation) {
        assertThat(publicMethodPath(method, operation.method())).containsExactly(operation.path());
        assertThat(operation.pathParameters()).isEmpty();
        assertThat(operation.queryParameters()).isEmpty();
    }

    private String[] publicMethodPath(Method method, String httpMethod) {
        String prefix = mappingPath(
                AuthController.class.getAnnotation(RequestMapping.class).value(),
                AuthController.class.getAnnotation(RequestMapping.class).path()
        )[0];
        return Arrays.stream(methodPath(method, httpMethod))
                .map(path -> stripApiPrefix(prefix + path))
                .toArray(String[]::new);
    }

    private String[] methodPath(Method method, String httpMethod) {
        return switch (httpMethod) {
            case "GET" -> mappingPath(
                    method.getAnnotation(GetMapping.class).value(),
                    method.getAnnotation(GetMapping.class).path()
            );
            case "POST" -> mappingPath(
                    method.getAnnotation(PostMapping.class).value(),
                    method.getAnnotation(PostMapping.class).path()
            );
            default -> throw new IllegalArgumentException("Unsupported HTTP method in contract: " + httpMethod);
        };
    }

    private String[] mappingPath(String[] value, String[] path) {
        return value.length == 0 ? path : value;
    }

    private String stripApiPrefix(String path) {
        if (path.equals("/api")) {
            return "/";
        }
        return path.startsWith("/api/") ? path.substring("/api".length()) : path;
    }

    private void assertResponseStatus(Method method, Contracts.ApiOperation operation, HttpStatus expectedStatus) {
        ResponseStatus responseStatus = method.getAnnotation(ResponseStatus.class);
        assertThat(responseStatus).isNotNull();
        HttpStatus effectiveStatus = responseStatus.code() == HttpStatus.INTERNAL_SERVER_ERROR
                ? responseStatus.value()
                : responseStatus.code();
        assertThat(effectiveStatus).isEqualTo(expectedStatus);
        assertThat(operation.successStatuses()).containsExactly(expectedStatus.value());
    }
}

package com.learningassistant.identity.interfaces.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.identity.application.AuthApplicationService;
import com.learningassistant.identity.application.AuthUserView;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;

class AuthenticatedUserResolverTest {
    @Test
    void requireCurrentUserPrefersBearerAccessTokenOverBrowserCookie() {
        AuthApplicationService service = mock(AuthApplicationService.class);
        AuthenticatedUserResolver resolver = new AuthenticatedUserResolver(service);
        AuthUserView user = user();
        when(service.authenticateAccessToken("bearer-access")).thenReturn(user);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer bearer-access");
        request.setCookies(new Cookie(AuthCookieWriter.ACCESS_COOKIE_NAME, "cookie-access"));

        AuthUserView resolved = resolver.requireCurrentUser(request);

        assertThat(resolved).isSameAs(user);
        verify(service).authenticateAccessToken("bearer-access");
    }

    @Test
    void requireCurrentUserFallsBackToBrowserCookieWhenBearerIsAbsentOrBlank() {
        AuthApplicationService service = mock(AuthApplicationService.class);
        AuthenticatedUserResolver resolver = new AuthenticatedUserResolver(service);
        AuthUserView user = user();
        when(service.authenticateAccessToken("cookie-access")).thenReturn(user);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer   ");
        request.setCookies(new Cookie(AuthCookieWriter.ACCESS_COOKIE_NAME, "cookie-access"));

        AuthUserView resolved = resolver.requireCurrentUser(request);

        assertThat(resolved).isSameAs(user);
        verify(service).authenticateAccessToken("cookie-access");
    }

    private static AuthUserView user() {
        return new AuthUserView("u1", "u@example.com", "鉴权用户", Contracts.UserStatuses.ACTIVE);
    }
}

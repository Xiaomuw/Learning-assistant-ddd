package com.learningassistant.identity.interfaces.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.learningassistant.identity.application.AuthApplicationProperties;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

class AuthCookieWriterTest {
    @Test
    void setAuthCookiesEmitsHttpOnlySameSiteSessionCookiesForBrowserH5() {
        AuthCookieWriter writer = new AuthCookieWriter(properties(true));
        MockHttpServletResponse response = new MockHttpServletResponse();

        writer.setAuthCookies(response, "access-token", "refresh-token");

        assertThat(response.getCookies()).hasSize(2);
        assertCookie(
                response.getCookie(AuthCookieWriter.ACCESS_COOKIE_NAME),
                "access-token",
                15 * 60,
                true
        );
        assertCookie(
                response.getCookie(AuthCookieWriter.REFRESH_COOKIE_NAME),
                "refresh-token",
                7 * 24 * 60 * 60,
                true
        );
    }

    @Test
    void clearAuthCookiesExpiresBothBrowserSessionCookies() {
        AuthCookieWriter writer = new AuthCookieWriter(properties(false));
        MockHttpServletResponse response = new MockHttpServletResponse();

        writer.clearAuthCookies(response);

        assertThat(response.getCookies()).hasSize(2);
        assertCookie(response.getCookie(AuthCookieWriter.ACCESS_COOKIE_NAME), "", 0, false);
        assertCookie(response.getCookie(AuthCookieWriter.REFRESH_COOKIE_NAME), "", 0, false);
    }

    private static AuthApplicationProperties properties(boolean cookieSecure) {
        return new AuthApplicationProperties(
                "test-secret-key-for-cookie-writer",
                15,
                7,
                600,
                60,
                cookieSecure,
                "123456"
        );
    }

    private static void assertCookie(Cookie cookie, String value, int maxAge, boolean secure) {
        assertThat(cookie).isNotNull();
        assertThat(cookie.getValue()).isEqualTo(value);
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.getSecure()).isEqualTo(secure);
        assertThat(cookie.getPath()).isEqualTo("/");
        assertThat(cookie.getMaxAge()).isEqualTo(maxAge);
        assertThat(cookie.getAttribute("SameSite")).isEqualTo("Lax");
    }
}

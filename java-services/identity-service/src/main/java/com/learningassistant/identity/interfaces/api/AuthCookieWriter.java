package com.learningassistant.identity.interfaces.api;

import com.learningassistant.identity.application.AuthApplicationProperties;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;

@Component
public class AuthCookieWriter {
    public static final String ACCESS_COOKIE_NAME = "la_access_token";
    public static final String REFRESH_COOKIE_NAME = "la_refresh_token";
    private static final String COOKIE_PATH = "/";

    private final AuthApplicationProperties properties;

    public AuthCookieWriter(AuthApplicationProperties properties) {
        this.properties = properties;
    }

    public void setAuthCookies(HttpServletResponse response, String accessToken, String refreshToken) {
        response.addCookie(cookie(ACCESS_COOKIE_NAME, accessToken, properties.accessTokenMinutes() * 60));
        response.addCookie(cookie(REFRESH_COOKIE_NAME, refreshToken, properties.refreshTokenDays() * 24 * 60 * 60));
    }

    public void clearAuthCookies(HttpServletResponse response) {
        response.addCookie(cookie(ACCESS_COOKIE_NAME, "", 0));
        response.addCookie(cookie(REFRESH_COOKIE_NAME, "", 0));
    }

    private Cookie cookie(String name, String value, int maxAge) {
        Cookie cookie = new Cookie(name, value);
        cookie.setHttpOnly(true);
        cookie.setSecure(properties.cookieSecure());
        cookie.setPath(COOKIE_PATH);
        cookie.setMaxAge(maxAge);
        cookie.setAttribute("SameSite", "Lax");
        return cookie;
    }
}

package com.learningassistant.identity.interfaces.api;

import com.learningassistant.identity.application.AuthApplicationService;
import com.learningassistant.identity.application.AuthUserView;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

@Component
public class AuthenticatedUserResolver {
    private final AuthApplicationService authApplicationService;

    public AuthenticatedUserResolver(AuthApplicationService authApplicationService) {
        this.authApplicationService = authApplicationService;
    }

    public AuthUserView requireCurrentUser(HttpServletRequest request) {
        String token = bearerToken(request);
        if (token == null || token.isBlank()) {
            token = cookieToken(request);
        }
        return authApplicationService.authenticateAccessToken(token);
    }

    private String bearerToken(HttpServletRequest request) {
        String authorization = request.getHeader("Authorization");
        if (authorization == null) {
            return null;
        }
        String trimmed = authorization.trim();
        if (!trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        return trimmed.substring(7).trim();
    }

    private String cookieToken(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (AuthCookieWriter.ACCESS_COOKIE_NAME.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }
}

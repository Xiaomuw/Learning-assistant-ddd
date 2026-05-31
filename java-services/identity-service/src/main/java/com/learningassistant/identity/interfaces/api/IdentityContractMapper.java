package com.learningassistant.identity.interfaces.api;

import com.learningassistant.contracts.generated.Contracts.AuthEnvelope;
import com.learningassistant.contracts.generated.Contracts.AuthTokenEnvelope;
import com.learningassistant.contracts.generated.Contracts.ChangePasswordRequest;
import com.learningassistant.contracts.generated.Contracts.MessageResponse;
import com.learningassistant.contracts.generated.Contracts.SendRegisterCodeResponse;
import com.learningassistant.contracts.generated.Contracts.User;
import com.learningassistant.contracts.generated.Contracts.UserProfile;
import com.learningassistant.contracts.generated.Contracts.UserProfileUpdateRequest;
import com.learningassistant.identity.application.AuthSession;
import com.learningassistant.identity.application.AuthUserView;
import com.learningassistant.identity.application.RegisterCodeDispatch;
import com.learningassistant.identity.application.UserProfileUpdate;
import com.learningassistant.identity.application.UserProfileView;

final class IdentityContractMapper {
    private IdentityContractMapper() {
    }

    static SendRegisterCodeResponse sendRegisterCodeResponse(RegisterCodeDispatch dispatch) {
        return new SendRegisterCodeResponse(
                dispatch.expiresInSeconds(),
                dispatch.message(),
                dispatch.resendAfterSeconds(),
                dispatch.resendAfterSeconds()
        );
    }

    static AuthEnvelope cookieSession(AuthSession session) {
        return new AuthEnvelope(null, null, user(session.user()));
    }

    static AuthEnvelope bearerCookieSession(AuthSession session) {
        return new AuthEnvelope(session.accessToken(), session.refreshToken(), user(session.user()));
    }

    static AuthEnvelope currentUser(AuthUserView user) {
        return new AuthEnvelope(null, null, user(user));
    }

    static AuthTokenEnvelope tokenSession(AuthSession session) {
        return new AuthTokenEnvelope(
                session.accessToken(),
                session.expiresInSeconds(),
                session.refreshToken(),
                "bearer",
                user(session.user())
        );
    }

    static MessageResponse message(String message) {
        return new MessageResponse(message);
    }

    static UserProfile profile(UserProfileView profile) {
        return new UserProfile(
                profile.agentStyleName(),
                profile.agentStylePrompt(),
                profile.displayName(),
                profile.onboardingCompleted(),
                profile.userId()
        );
    }

    static UserProfileUpdate profileUpdate(UserProfileUpdateRequest request) {
        return new UserProfileUpdate(
                request == null ? null : request.displayName(),
                request == null ? null : request.agentStyleName(),
                request == null ? null : request.agentStylePrompt(),
                request == null ? null : request.onboardingCompleted()
        );
    }

    static String effectiveCurrentPassword(ChangePasswordRequest request) {
        String currentPassword = request == null ? null : request.currentPassword();
        if (currentPassword == null || currentPassword.isBlank()) {
            return request == null ? null : request.oldPassword();
        }
        return currentPassword;
    }

    private static User user(AuthUserView user) {
        return new User(user.displayName(), user.email(), user.id(), user.status());
    }
}

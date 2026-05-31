package com.learningassistant.identity.interfaces.api;

import com.learningassistant.contracts.generated.Contracts.UserProfile;
import com.learningassistant.contracts.generated.Contracts.UserProfileUpdateRequest;
import com.learningassistant.identity.application.AuthApplicationService;
import com.learningassistant.identity.application.AuthUserView;
import com.learningassistant.identity.application.IdentityApplicationException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/users/{user_id}/profile")
public class UserProfileController {
    private final AuthApplicationService authApplicationService;
    private final AuthenticatedUserResolver authenticatedUserResolver;

    public UserProfileController(
            AuthApplicationService authApplicationService,
            AuthenticatedUserResolver authenticatedUserResolver
    ) {
        this.authApplicationService = authApplicationService;
        this.authenticatedUserResolver = authenticatedUserResolver;
    }

    @GetMapping
    public UserProfile getProfile(
            @PathVariable("user_id") String userId,
            HttpServletRequest request
    ) {
        requireMatchingUser(userId, request);
        return IdentityContractMapper.profile(authApplicationService.getProfile(userId));
    }

    @PutMapping
    public UserProfile updateProfile(
            @PathVariable("user_id") String userId,
            @RequestBody UserProfileUpdateRequest body,
            HttpServletRequest request
    ) {
        requireMatchingUser(userId, request);
        return IdentityContractMapper.profile(
                authApplicationService.updateProfile(userId, IdentityContractMapper.profileUpdate(body))
        );
    }

    private void requireMatchingUser(String userId, HttpServletRequest request) {
        AuthUserView currentUser = authenticatedUserResolver.requireCurrentUser(request);
        if (!currentUser.id().equals(userId)) {
            throw IdentityApplicationException.forbidden("用户无权访问该资料");
        }
    }
}

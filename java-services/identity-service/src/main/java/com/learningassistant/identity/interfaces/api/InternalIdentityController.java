package com.learningassistant.identity.interfaces.api;

import com.learningassistant.contracts.generated.Contracts.InternalUser;
import com.learningassistant.identity.application.AuthApplicationService;
import com.learningassistant.identity.application.AuthUserView;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/identity")
public class InternalIdentityController {
    private final AuthApplicationService authApplicationService;

    public InternalIdentityController(AuthApplicationService authApplicationService) {
        this.authApplicationService = authApplicationService;
    }

    @GetMapping("/users/{user_id}")
    public InternalUser getUserById(@PathVariable("user_id") String userId) {
        AuthUserView user = authApplicationService.findUser(userId);
        return new InternalUser(user.displayName(), user.email(), user.id(), user.status());
    }
}

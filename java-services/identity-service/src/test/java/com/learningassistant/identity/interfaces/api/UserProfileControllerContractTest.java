package com.learningassistant.identity.interfaces.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.contracts.generated.Contracts.UserProfile;
import com.learningassistant.contracts.generated.Contracts.UserProfileUpdateRequest;
import com.learningassistant.identity.application.AuthApplicationService;
import com.learningassistant.identity.application.AuthUserView;
import com.learningassistant.identity.application.UserProfileUpdate;
import com.learningassistant.identity.application.UserProfileView;
import jakarta.servlet.http.HttpServletRequest;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;

class UserProfileControllerContractTest {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void publicUserProfileRoutesStayAlignedWithGeneratedOpenApiOperations() throws Exception {
        assertRoute(
                UserProfileController.class.getMethod("getProfile", String.class, HttpServletRequest.class),
                Contracts.PublicApiOperations.GET_USER_PROFILE
        );
        assertRoute(
                UserProfileController.class.getMethod(
                        "updateProfile",
                        String.class,
                        UserProfileUpdateRequest.class,
                        HttpServletRequest.class
                ),
                Contracts.PublicApiOperations.UPDATE_USER_PROFILE
        );
    }

    @Test
    void updateProfileUsesGeneratedRequestAndResponseContract() throws Exception {
        AuthApplicationService service = mock(AuthApplicationService.class);
        AuthenticatedUserResolver resolver = mock(AuthenticatedUserResolver.class);
        UserProfileController controller = new UserProfileController(service, resolver);
        UserProfileUpdateRequest request = objectMapper.readValue("""
                {
                  "display_name": "小木同学",
                  "agent_style_name": "苏格拉底式教练",
                  "agent_style_prompt": "多问问题，少直接给答案。",
                  "onboarding_completed": true
                }
                """, UserProfileUpdateRequest.class);
        MockHttpServletRequest servletRequest = new MockHttpServletRequest();
        when(resolver.requireCurrentUser(servletRequest))
                .thenReturn(new AuthUserView("u1", "u@example.com", "小木", Contracts.UserStatuses.ACTIVE));
        when(service.updateProfile(eq("u1"), org.mockito.ArgumentMatchers.any(UserProfileUpdate.class)))
                .thenReturn(new UserProfileView(
                        "u1",
                        "小木同学",
                        "苏格拉底式教练",
                        "多问问题，少直接给答案。",
                        true
                ));

        UserProfile response = controller.updateProfile("u1", request, servletRequest);

        ArgumentCaptor<UserProfileUpdate> updateCaptor = ArgumentCaptor.forClass(UserProfileUpdate.class);
        verify(service).updateProfile(eq("u1"), updateCaptor.capture());
        UserProfileUpdate update = updateCaptor.getValue();
        assertThat(update.displayName()).isEqualTo("小木同学");
        assertThat(update.agentStyleName()).isEqualTo("苏格拉底式教练");
        assertThat(update.agentStylePrompt()).isEqualTo("多问问题，少直接给答案。");
        assertThat(update.onboardingCompleted()).isTrue();
        assertThat(response.userId()).isEqualTo("u1");
        assertThat(response.displayName()).isEqualTo("小木同学");
        assertThat(response.agentStyleName()).isEqualTo("苏格拉底式教练");
    }

    @Test
    void rejectsProfileAccessWhenPathUserDiffersFromAuthenticatedUser() {
        AuthApplicationService service = mock(AuthApplicationService.class);
        AuthenticatedUserResolver resolver = mock(AuthenticatedUserResolver.class);
        UserProfileController controller = new UserProfileController(service, resolver);
        MockHttpServletRequest servletRequest = new MockHttpServletRequest();
        when(resolver.requireCurrentUser(servletRequest))
                .thenReturn(new AuthUserView("u1", "u@example.com", "小木", Contracts.UserStatuses.ACTIVE));

        assertThatThrownBy(() -> controller.getProfile("u2", servletRequest))
                .isInstanceOf(com.learningassistant.identity.application.IdentityApplicationException.class)
                .hasMessageContaining("无权访问");
        assertThatThrownBy(() -> controller.updateProfile(
                "u2",
                new UserProfileUpdateRequest(null, null, "越权用户", null),
                servletRequest
        ))
                .isInstanceOf(com.learningassistant.identity.application.IdentityApplicationException.class)
                .hasMessageContaining("无权访问");

        verify(service, never()).getProfile("u2");
        verify(service, never()).updateProfile(eq("u2"), org.mockito.ArgumentMatchers.any(UserProfileUpdate.class));
    }

    private void assertRoute(Method method, Contracts.ApiOperation operation) {
        assertThat(publicMethodPath(method, operation.method())).containsExactly(operation.path());
        assertPathVariableNames(method, operation);
        assertThat(operation.queryParameters()).isEmpty();
    }

    private String[] publicMethodPath(Method method, String httpMethod) {
        String prefix = mappingPath(
                UserProfileController.class.getAnnotation(RequestMapping.class).value(),
                UserProfileController.class.getAnnotation(RequestMapping.class).path()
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
            case "PUT" -> mappingPath(
                    method.getAnnotation(PutMapping.class).value(),
                    method.getAnnotation(PutMapping.class).path()
            );
            default -> throw new IllegalArgumentException("Unsupported HTTP method in contract: " + httpMethod);
        };
    }

    private String[] mappingPath(String[] value, String[] path) {
        if (value.length != 0) {
            return value;
        }
        return path.length == 0 ? new String[]{""} : path;
    }

    private String stripApiPrefix(String path) {
        if (path.equals("/api")) {
            return "/";
        }
        return path.startsWith("/api/") ? path.substring("/api".length()) : path;
    }

    private void assertPathVariableNames(Method method, Contracts.ApiOperation operation) {
        List<String> pathVariableNames = Arrays.stream(method.getParameters())
                .flatMap(parameter -> Arrays.stream(parameter.getAnnotationsByType(PathVariable.class)))
                .map(this::pathVariableName)
                .toList();

        assertThat(pathVariableNames).containsExactlyElementsOf(operation.pathParameters());
    }

    private String pathVariableName(PathVariable annotation) {
        return annotation.name().isBlank() ? annotation.value() : annotation.name();
    }
}

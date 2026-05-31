package com.learningassistant.identity.interfaces.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.contracts.generated.Contracts.InternalUser;
import com.learningassistant.identity.application.AuthApplicationService;
import com.learningassistant.identity.application.AuthUserView;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;

class InternalIdentityControllerTest {
    @Test
    void internalIdentityRoutesStayAlignedWithGeneratedOpenApiOperations() throws Exception {
        assertRoute(
                InternalIdentityController.class.getMethod("getUserById", String.class),
                Contracts.InternalApiOperations.GET_USER_BY_ID
        );
    }

    @Test
    void returnsGeneratedInternalUserContract() {
        AuthApplicationService service = mock(AuthApplicationService.class);
        when(service.findUser("user-1")).thenReturn(new AuthUserView(
                "user-1",
                "u@example.com",
                "User One",
                Contracts.UserStatuses.ACTIVE
        ));
        InternalIdentityController controller = new InternalIdentityController(service);

        InternalUser response = controller.getUserById("user-1");

        assertThat(response.id()).isEqualTo("user-1");
        assertThat(response.email()).isEqualTo("u@example.com");
        assertThat(response.displayName()).isEqualTo("User One");
        assertThat(response.status()).isEqualTo(Contracts.UserStatuses.ACTIVE);
    }

    private void assertRoute(Method method, Contracts.ApiOperation operation) {
        assertThat(prefixedMethodPath(method, operation.method())).containsExactly(operation.path());
        assertPathVariableNames(method, operation);
        assertThat(operation.queryParameters()).isEmpty();
    }

    private String[] prefixedMethodPath(Method method, String httpMethod) {
        String prefix = mappingPath(
                InternalIdentityController.class.getAnnotation(RequestMapping.class).value(),
                InternalIdentityController.class.getAnnotation(RequestMapping.class).path()
        )[0];
        return Arrays.stream(methodPath(method, httpMethod))
                .map(path -> prefix + path)
                .toArray(String[]::new);
    }

    private String[] methodPath(Method method, String httpMethod) {
        return switch (httpMethod) {
            case "GET" -> mappingPath(
                    method.getAnnotation(GetMapping.class).value(),
                    method.getAnnotation(GetMapping.class).path()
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

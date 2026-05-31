package com.learningassistant.gateway.interfaces.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.contracts.generated.Contracts.AuthEnvelope;
import com.learningassistant.contracts.generated.Contracts.ErrorResponse;
import com.learningassistant.gateway.application.GatewayRoutingProperties;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.util.UriComponentsBuilder;
import reactor.core.publisher.Mono;

@RestController
@RequestMapping("/api")
public class GatewayProxyController {
    private static final String PUBLIC_API_PREFIX = "/api";
    private static final String AUTHENTICATED_USER_HEADER = "X-Authenticated-User-ID";
    private static final Pattern PATH_PARAM_PATTERN = Pattern.compile("\\{[^/{}]+}");
    private static final List<Contracts.ApiOperation> AUTH_OPERATIONS = List.of(
            Contracts.PublicApiOperations.SEND_REGISTER_CODE,
            Contracts.PublicApiOperations.COMPLETE_REGISTER,
            Contracts.PublicApiOperations.LEGACY_REGISTER,
            Contracts.PublicApiOperations.LOGIN,
            Contracts.PublicApiOperations.REFRESH,
            Contracts.PublicApiOperations.LOGOUT,
            Contracts.PublicApiOperations.CHANGE_PASSWORD,
            Contracts.PublicApiOperations.ME,
            Contracts.PublicApiOperations.WECHAT_MINI_LOGIN,
            Contracts.PublicApiOperations.WECHAT_MINI_REFRESH,
            Contracts.PublicApiOperations.WECHAT_MINI_LOGOUT
    );
    private static final List<Contracts.ApiOperation> CONVERSATION_OPERATIONS = List.of(
            Contracts.PublicApiOperations.STREAM_CHAT,
            Contracts.PublicApiOperations.CHAT_SYNC,
            Contracts.PublicApiOperations.GET_CHAT_JOB,
            Contracts.PublicApiOperations.POLL_CHAT_JOB
    );
    private static final List<Contracts.ApiOperation> USER_SESSION_OPERATIONS = List.of(
            Contracts.PublicApiOperations.LIST_SESSIONS,
            Contracts.PublicApiOperations.DELETE_SESSION
    );
    private static final List<Contracts.ApiOperation> KNOWLEDGE_OPERATIONS = List.of(
            Contracts.PublicApiOperations.LIST_SUBJECTS,
            Contracts.PublicApiOperations.CREATE_SUBJECT,
            Contracts.PublicApiOperations.GET_SUBJECT,
            Contracts.PublicApiOperations.UPDATE_SUBJECT,
            Contracts.PublicApiOperations.DELETE_SUBJECT,
            Contracts.PublicApiOperations.SUBJECT_KNOWLEDGE_STATUS,
            Contracts.PublicApiOperations.GENERATE_SUBJECT_KNOWLEDGE_BASE,
            Contracts.PublicApiOperations.LIST_NOTEBOOKS,
            Contracts.PublicApiOperations.CREATE_NOTEBOOK,
            Contracts.PublicApiOperations.GET_NOTEBOOK,
            Contracts.PublicApiOperations.UPDATE_NOTEBOOK,
            Contracts.PublicApiOperations.DELETE_NOTEBOOK,
            Contracts.PublicApiOperations.NOTEBOOK_KNOWLEDGE_STATUS,
            Contracts.PublicApiOperations.GENERATE_NOTEBOOK_KNOWLEDGE_BASE,
            Contracts.PublicApiOperations.UPLOAD_PDF,
            Contracts.PublicApiOperations.UPLOAD_URLS
    );
    private static final List<Contracts.ApiOperation> PRACTICE_OPERATIONS = List.of(
            Contracts.PublicApiOperations.PRACTICE_RECOMMENDATIONS,
            Contracts.PublicApiOperations.LATEST_QUIZ,
            Contracts.PublicApiOperations.CREATE_PRACTICE_PACK,
            Contracts.PublicApiOperations.SUBMIT_PRACTICE_ATTEMPT
    );
    private static final List<Contracts.ApiOperation> MASTERY_OPERATIONS = List.of(
            Contracts.PublicApiOperations.USER_MEMORY,
            Contracts.PublicApiOperations.KNOWLEDGE_MASTERY,
            Contracts.PublicApiOperations.LEARNING_CENTER
    );
    private static final List<Contracts.ApiOperation> USER_PROFILE_OPERATIONS = List.of(
            Contracts.PublicApiOperations.GET_USER_PROFILE,
            Contracts.PublicApiOperations.UPDATE_USER_PROFILE
    );
    private static final List<Contracts.ApiOperation> SETTINGS_OPERATIONS = List.of(
            Contracts.PublicApiOperations.GET_MODEL_SETTINGS,
            Contracts.PublicApiOperations.UPDATE_MODEL_SETTINGS,
            Contracts.PublicApiOperations.MODEL_HEALTH,
            Contracts.PublicApiOperations.LANGSMITH_HEALTH
    );

    private final GatewayRoutingProperties properties;
    private final WebClient webClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public GatewayProxyController(GatewayRoutingProperties properties, WebClient.Builder webClientBuilder) {
        this.properties = properties;
        this.webClient = webClientBuilder.build();
    }

    @RequestMapping("/**")
    public Mono<Void> proxy(
            ServerWebExchange exchange,
            @RequestBody(required = false) Mono<byte[]> requestBody
    ) {
        String path = exchange.getRequest().getURI().getRawPath();
        HttpMethod method = exchange.getRequest().getMethod();
        Set<String> queryParamNames = exchange.getRequest().getQueryParams().keySet();
        if (isAuthPath(path, method, queryParamNames)) {
            return forward(exchange, requestBody, properties.identityServiceUrl(), null);
        }
        String targetBaseUrl = routeFor(path, method, queryParamNames);
        if (targetBaseUrl == null) {
            return errorResponse(exchange, new ResponseStatusException(HttpStatus.BAD_GATEWAY, "gateway_route_not_configured"));
        }
        return authenticate(exchange)
                .flatMap(userId -> forward(exchange, requestBody, targetBaseUrl, userId))
                .onErrorResume(ResponseStatusException.class, exc -> errorResponse(exchange, exc));
    }

    private Mono<String> authenticate(ServerWebExchange exchange) {
        Contracts.ApiRequest apiRequest = Contracts.buildPublicApiRequest(Contracts.PublicApiOperations.ME);
        return webClient.method(HttpMethod.valueOf(apiRequest.method()))
                .uri(properties.identityServiceUrl() + apiRequest.path())
                .headers(headers -> copyAuthHeaders(exchange.getRequest().getHeaders(), headers))
                .exchangeToMono(response -> {
                    if (!Contracts.isExpectedSuccessStatus(apiRequest, response.statusCode().value())) {
                        return Mono.error(new ResponseStatusException(HttpStatus.UNAUTHORIZED, "authentication_required"));
                    }
                    return response.bodyToMono(AuthEnvelope.class)
                            .switchIfEmpty(Mono.error(new ResponseStatusException(
                                    HttpStatus.UNAUTHORIZED,
                                    "authentication_required"
                            )))
                            .map(this::extractUserId)
                            .onErrorMap(
                                    exc -> !(exc instanceof ResponseStatusException),
                                    exc -> new ResponseStatusException(
                                            HttpStatus.UNAUTHORIZED,
                                            "authentication_required",
                                            exc
                                    )
                            );
                })
                .onErrorMap(
                        exc -> !(exc instanceof ResponseStatusException),
                        exc -> new ResponseStatusException(HttpStatus.BAD_GATEWAY, "identity_auth_unavailable", exc)
                );
    }

    private Mono<Void> forward(
            ServerWebExchange exchange,
            Mono<byte[]> requestBody,
            String targetBaseUrl,
            String authenticatedUserId
    ) {
        return requestBody.defaultIfEmpty(new byte[0]).flatMap(body -> {
            HttpMethod method = exchange.getRequest().getMethod();
            URI targetUri = targetUri(targetBaseUrl, exchange);
            WebClient.RequestBodySpec requestSpec = webClient.method(method)
                    .uri(targetUri)
                    .headers(headers -> {
                        copyProxyHeaders(exchange.getRequest().getHeaders(), headers);
                        if (authenticatedUserId != null && !authenticatedUserId.isBlank()) {
                            headers.set(AUTHENTICATED_USER_HEADER, authenticatedUserId);
                        }
                    });
            if (body.length == 0) {
                return requestSpec.exchangeToMono(response -> writeResponse(exchange, response));
            }
            return requestSpec.bodyValue(body).exchangeToMono(response -> writeResponse(exchange, response));
        }).onErrorResume(ResponseStatusException.class, exc -> errorResponse(exchange, exc))
                .onErrorResume(exc -> errorResponse(
                        exchange,
                        new ResponseStatusException(HttpStatus.BAD_GATEWAY, "gateway_upstream_unavailable", exc)
                ));
    }

    private Mono<Void> writeResponse(ServerWebExchange exchange, ClientResponse clientResponse) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(clientResponse.statusCode());
        response.getHeaders().addAll(filteredResponseHeaders(clientResponse.headers().asHttpHeaders()));
        return response.writeWith(clientResponse.bodyToFlux(DataBuffer.class));
    }

    private HttpHeaders filteredResponseHeaders(HttpHeaders sourceHeaders) {
        HttpHeaders headers = new HttpHeaders();
        Set<String> connectionHeaderNames = connectionHeaderNames(sourceHeaders);
        sourceHeaders.forEach((name, values) -> {
            if (shouldForwardHeader(name, connectionHeaderNames)) {
                headers.addAll(name, values);
            }
        });
        return headers;
    }

    private URI targetUri(String targetBaseUrl, ServerWebExchange exchange) {
        String rawPath = exchange.getRequest().getURI().getRawPath();
        String rawQuery = exchange.getRequest().getURI().getRawQuery();
        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(targetBaseUrl).path(rawPath);
        if (rawQuery != null && !rawQuery.isBlank()) {
            builder.query(rawQuery);
        }
        return builder.build(true).toUri();
    }

    private boolean isAuthPath(String path, HttpMethod method, Collection<String> queryParamNames) {
        return matchesPublicOperation(path, method, queryParamNames, AUTH_OPERATIONS);
    }

    private boolean isConversationPath(String path, HttpMethod method, Collection<String> queryParamNames) {
        return matchesPublicOperation(path, method, queryParamNames, CONVERSATION_OPERATIONS);
    }

    private String routeFor(String path, HttpMethod method, Collection<String> queryParamNames) {
        if (isConversationPath(path, method, queryParamNames) || isUserSessionsPath(path, method, queryParamNames)) {
            return properties.conversationServiceUrl();
        }
        if (isKnowledgePath(path, method, queryParamNames)) {
            return properties.knowledgeServiceUrl();
        }
        if (isPracticePath(path, method, queryParamNames)) {
            return properties.practiceServiceUrl();
        }
        if (isMasteryPath(path, method, queryParamNames)) {
            return properties.masteryServiceUrl();
        }
        if (isSettingsPath(path, method, queryParamNames)) {
            return properties.settingsServiceUrl();
        }
        if (isUserProfilePath(path, method, queryParamNames)) {
            return properties.identityServiceUrl();
        }
        return null;
    }

    private boolean isKnowledgePath(String path, HttpMethod method, Collection<String> queryParamNames) {
        return matchesPublicOperation(path, method, queryParamNames, KNOWLEDGE_OPERATIONS);
    }

    private boolean isPracticePath(String path, HttpMethod method, Collection<String> queryParamNames) {
        return matchesPublicOperation(path, method, queryParamNames, PRACTICE_OPERATIONS);
    }

    private boolean isMasteryPath(String path, HttpMethod method, Collection<String> queryParamNames) {
        return matchesPublicOperation(path, method, queryParamNames, MASTERY_OPERATIONS);
    }

    private boolean isUserSessionsPath(String path, HttpMethod method, Collection<String> queryParamNames) {
        return matchesPublicOperation(path, method, queryParamNames, USER_SESSION_OPERATIONS);
    }

    private boolean isUserProfilePath(String path, HttpMethod method, Collection<String> queryParamNames) {
        return matchesPublicOperation(path, method, queryParamNames, USER_PROFILE_OPERATIONS);
    }

    private boolean isSettingsPath(String path, HttpMethod method, Collection<String> queryParamNames) {
        return matchesPublicOperation(path, method, queryParamNames, SETTINGS_OPERATIONS);
    }

    private boolean matchesPublicOperation(
            String path,
            HttpMethod method,
            Collection<String> queryParamNames,
            List<Contracts.ApiOperation> operations
    ) {
        return operations.stream().anyMatch(operation -> matchesPublicOperation(path, method, queryParamNames, operation));
    }

    private boolean matchesPublicOperation(
            String path,
            HttpMethod method,
            Collection<String> queryParamNames,
            Contracts.ApiOperation operation
    ) {
        if (method == null || !method.name().equalsIgnoreCase(operation.method())) {
            return false;
        }
        if (!operation.queryParameters().containsAll(queryParamNames)) {
            return false;
        }
        String template = PUBLIC_API_PREFIX + operation.path();
        Matcher matcher = PATH_PARAM_PATTERN.matcher(template);
        StringBuilder regex = new StringBuilder("^");
        int index = 0;
        while (matcher.find()) {
            regex.append(Pattern.quote(template.substring(index, matcher.start())));
            regex.append("[^/]+");
            index = matcher.end();
        }
        regex.append(Pattern.quote(template.substring(index)));
        regex.append("$");
        return Pattern.matches(regex.toString(), path);
    }

    private void copyAuthHeaders(HttpHeaders source, HttpHeaders target) {
        if (source.containsKey(HttpHeaders.AUTHORIZATION)) {
            target.put(HttpHeaders.AUTHORIZATION, source.get(HttpHeaders.AUTHORIZATION));
        }
        if (source.containsKey(HttpHeaders.COOKIE)) {
            target.put(HttpHeaders.COOKIE, source.get(HttpHeaders.COOKIE));
        }
    }

    private void copyProxyHeaders(HttpHeaders source, HttpHeaders target) {
        Set<String> connectionHeaderNames = connectionHeaderNames(source);
        source.forEach((name, values) -> {
            if (shouldForwardHeader(name, connectionHeaderNames)) {
                target.addAll(name, values);
            }
        });
    }

    private boolean shouldForwardHeader(String name, Set<String> connectionHeaderNames) {
        String normalized = normalizeHeaderName(name);
        return !HttpHeaders.HOST.equalsIgnoreCase(name)
                && !HttpHeaders.CONTENT_LENGTH.equalsIgnoreCase(name)
                && !HttpHeaders.TRANSFER_ENCODING.equalsIgnoreCase(name)
                && !HttpHeaders.CONNECTION.equalsIgnoreCase(name)
                && !"keep-alive".equals(normalized)
                && !"proxy-authenticate".equals(normalized)
                && !"proxy-authorization".equals(normalized)
                && !"te".equals(normalized)
                && !"trailer".equals(normalized)
                && !"upgrade".equals(normalized)
                && !AUTHENTICATED_USER_HEADER.equalsIgnoreCase(name)
                && !connectionHeaderNames.contains(normalized);
    }

    private Set<String> connectionHeaderNames(HttpHeaders source) {
        List<String> values = source.get(HttpHeaders.CONNECTION);
        if (values == null || values.isEmpty()) {
            return Set.of();
        }
        return values.stream()
                .flatMap(value -> List.of(value.split(",")).stream())
                .map(this::normalizeHeaderName)
                .filter(value -> !value.isBlank())
                .collect(java.util.stream.Collectors.toSet());
    }

    private String normalizeHeaderName(String name) {
        return String.valueOf(name == null ? "" : name).trim().toLowerCase(Locale.ROOT);
    }

    private String extractUserId(AuthEnvelope envelope) {
        if (envelope != null && envelope.user() != null) {
            String userId = envelope.user().id() == null ? "" : envelope.user().id().trim();
            if (!userId.isBlank()) {
                return userId;
            }
        }
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "authentication_required");
    }

    private Mono<Void> errorResponse(ServerWebExchange exchange, ResponseStatusException exc) {
        HttpStatusCode status = exc.getStatusCode();
        String reason = exc.getReason() == null ? "gateway_error" : exc.getReason();
        ErrorResponse error = new ErrorResponse(reason, reason, reason, reason);
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(errorBytes(error))));
    }

    private byte[] errorBytes(ErrorResponse error) {
        try {
            return objectMapper.writeValueAsBytes(error);
        } catch (JsonProcessingException exc) {
            return "{\"code\":\"gateway_error\",\"detail\":\"gateway_error\",\"error\":\"gateway_error\",\"reason\":\"gateway_error\"}"
                    .getBytes(StandardCharsets.UTF_8);
        }
    }
}

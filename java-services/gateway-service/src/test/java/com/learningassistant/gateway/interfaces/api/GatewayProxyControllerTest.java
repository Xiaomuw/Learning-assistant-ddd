package com.learningassistant.gateway.interfaces.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.gateway.application.GatewayRoutingProperties;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

class GatewayProxyControllerTest {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final GatewayRoutingProperties properties = new GatewayRoutingProperties(
            "http://identity",
            "http://conversation",
            "http://knowledge",
            "http://practice",
            "http://mastery",
            "http://settings"
    );

    @Test
    void authPathProxiesWithoutAuthenticationAndStripsInjectedUserHeader() {
        List<ClientRequest> requests = new ArrayList<>();
        GatewayProxyController controller = controller(requests, request -> ok("{\"user\":{\"id\":\"u1\"}}"));
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .post("/api/auth/login")
                .header("X-Authenticated-User-ID", "spoofed")
                .build());

        controller.proxy(exchange, Mono.empty()).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(bodyMap(exchange)).containsEntry("user", Map.of("id", "u1"));
        assertThat(requests).hasSize(1);
        assertThat(requests.getFirst().url()).isEqualTo(URI.create("http://identity/api/auth/login"));
        assertThat(requests.getFirst().headers()).doesNotContainKey("X-Authenticated-User-ID");
    }

    @Test
    void authRefreshProxiesBearerRefreshTokenWithoutAuthentication() {
        List<ClientRequest> requests = new ArrayList<>();
        GatewayProxyController controller = controller(requests, request -> ok("{\"user\":{\"id\":\"u1\"}}"));
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .post("/api/auth/refresh")
                .header(HttpHeaders.AUTHORIZATION, "Bearer refresh-token")
                .header("X-Authenticated-User-ID", "spoofed")
                .build());

        controller.proxy(exchange, Mono.empty()).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(bodyMap(exchange)).containsEntry("user", Map.of("id", "u1"));
        assertThat(requests).hasSize(1);
        assertThat(requests.getFirst().url()).isEqualTo(URI.create("http://identity/api/auth/refresh"));
        assertThat(requests.getFirst().headers().getFirst(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer refresh-token");
        assertThat(requests.getFirst().headers()).doesNotContainKey("X-Authenticated-User-ID");
    }

    @Test
    void protectedChatPathAuthenticatesThenInjectsAuthenticatedUserHeader() {
        List<ClientRequest> requests = new ArrayList<>();
        GatewayProxyController controller = controller(requests, request -> {
            if (request.url().getHost().equals("identity")) {
                return ok("{\"user\":{\"id\":\"u1\"}}");
            }
            return ok("{\"status\":\"pending\"}");
        });
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .post("/api/chat/sync")
                .header(HttpHeaders.AUTHORIZATION, "Bearer token")
                .build());

        controller.proxy(exchange, Mono.just("{}".getBytes())).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(requests).hasSize(2);
        assertThat(requests.getFirst().url()).isEqualTo(URI.create("http://identity/api/auth/me"));
        assertThat(requests.get(1).url()).isEqualTo(URI.create("http://conversation/api/chat/sync"));
        assertThat(requests.get(1).headers().getFirst("X-Authenticated-User-ID")).isEqualTo("u1");
        assertThat(requests.get(1).headers().getFirst(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer token");
    }

    @Test
    void protectedStreamChatPathWritesSseBodyToExchangeResponse() {
        List<ClientRequest> requests = new ArrayList<>();
        DefaultDataBufferFactory buffers = DefaultDataBufferFactory.sharedInstance;
        GatewayProxyController controller = controller(requests, request -> {
            if (request.url().getHost().equals("identity")) {
                return ok("{\"user\":{\"id\":\"u1\"}}");
            }
            return Mono.just(ClientResponse.create(HttpStatus.OK)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.TEXT_EVENT_STREAM_VALUE)
                    .body(Flux.just(
                            buffers.wrap("event:status\ndata:{\"message\":\"ok\"}\n\n".getBytes(StandardCharsets.UTF_8)),
                            buffers.wrap("event:answer_delta\ndata:{\"delta\":\"2\"}\n\n".getBytes(StandardCharsets.UTF_8)),
                            buffers.wrap("event:done\ndata:{}\n\n".getBytes(StandardCharsets.UTF_8))
                    ))
                    .build());
        });
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .post("/api/chat")
                .header(HttpHeaders.AUTHORIZATION, "Bearer token")
                .header(HttpHeaders.ACCEPT, MediaType.TEXT_EVENT_STREAM_VALUE)
                .build());

        controller.proxy(exchange, Mono.just("{}".getBytes(StandardCharsets.UTF_8))).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(exchange.getResponse().getHeaders().getContentType()).isNotNull();
        assertThat(exchange.getResponse().getHeaders().getContentType().isCompatibleWith(MediaType.TEXT_EVENT_STREAM)).isTrue();
        assertThat(requests).hasSize(2);
        assertThat(requests.get(1).url()).isEqualTo(URI.create("http://conversation/api/chat"));
        assertThat(requests.get(1).headers().getFirst("X-Authenticated-User-ID")).isEqualTo("u1");
        String body = new String(bodyBytes(exchange), StandardCharsets.UTF_8);
        assertThat(body)
                .contains("event:status")
                .contains("event:answer_delta")
                .contains("event:done");
    }

    @Test
    void proxyStripsHopByHopAndConnectionNamedHeadersBeforeForwarding() {
        List<ClientRequest> requests = new ArrayList<>();
        GatewayProxyController controller = controller(requests, request -> {
            if (request.url().getHost().equals("identity")) {
                return ok("{\"user\":{\"id\":\"u1\"}}");
            }
            return ok("{\"status\":\"pending\"}");
        });
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .post("/api/chat/sync")
                .header(HttpHeaders.AUTHORIZATION, "Bearer token")
                .header(HttpHeaders.CONNECTION, "X-Debug-Hop, Upgrade")
                .header(HttpHeaders.UPGRADE, "websocket")
                .header("X-Debug-Hop", "debug-value")
                .header("Keep-Alive", "timeout=5")
                .header("Proxy-Authorization", "Basic secret")
                .header("TE", "trailers")
                .header("X-Request-ID", "req-1")
                .build());

        controller.proxy(exchange, Mono.just("{}".getBytes())).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(requests).hasSize(2);
        ClientRequest forwarded = requests.get(1);
        assertThat(forwarded.headers().getFirst(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer token");
        assertThat(forwarded.headers().getFirst("X-Request-ID")).isEqualTo("req-1");
        assertThat(forwarded.headers()).doesNotContainKey(HttpHeaders.CONNECTION);
        assertThat(forwarded.headers()).doesNotContainKey(HttpHeaders.UPGRADE);
        assertThat(forwarded.headers()).doesNotContainKey("X-Debug-Hop");
        assertThat(forwarded.headers()).doesNotContainKey("Keep-Alive");
        assertThat(forwarded.headers()).doesNotContainKey("Proxy-Authorization");
        assertThat(forwarded.headers()).doesNotContainKey("TE");
    }

    @Test
    void proxyStripsHopByHopAndConnectionNamedHeadersFromDownstreamResponse() {
        List<ClientRequest> requests = new ArrayList<>();
        GatewayProxyController controller = controller(requests, request -> {
            if (request.url().getHost().equals("identity")) {
                return ok("{\"user\":{\"id\":\"u1\"}}");
            }
            return Mono.just(ClientResponse.create(HttpStatus.OK)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .header(HttpHeaders.CONNECTION, "X-Debug-Hop, Upgrade")
                    .header(HttpHeaders.TRANSFER_ENCODING, "chunked")
                    .header(HttpHeaders.UPGRADE, "websocket")
                    .header("X-Debug-Hop", "debug-value")
                    .header("Keep-Alive", "timeout=5")
                    .header("X-Authenticated-User-ID", "u1")
                    .header("X-Trace-ID", "trace-1")
                    .body("{\"status\":\"pending\"}")
                    .build());
        });
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .post("/api/chat/sync")
                .header(HttpHeaders.AUTHORIZATION, "Bearer token")
                .build());

        controller.proxy(exchange, Mono.just("{}".getBytes())).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(bodyMap(exchange)).containsEntry("status", "pending");
        HttpHeaders responseHeaders = exchange.getResponse().getHeaders();
        assertThat(responseHeaders.getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(responseHeaders.getFirst("X-Trace-ID")).isEqualTo("trace-1");
        assertThat(responseHeaders).doesNotContainKey(HttpHeaders.CONNECTION);
        assertThat(responseHeaders).doesNotContainKey(HttpHeaders.TRANSFER_ENCODING);
        assertThat(responseHeaders).doesNotContainKey(HttpHeaders.UPGRADE);
        assertThat(responseHeaders).doesNotContainKey("X-Debug-Hop");
        assertThat(responseHeaders).doesNotContainKey("Keep-Alive");
        assertThat(responseHeaders).doesNotContainKey("X-Authenticated-User-ID");
    }

    @Test
    void protectedKnowledgePathRoutesAfterAuthentication() {
        List<ClientRequest> requests = new ArrayList<>();
        GatewayProxyController controller = controller(requests, request -> {
            if (request.url().getHost().equals("identity")) {
                return ok("{\"user\":{\"id\":\"u1\"}}");
            }
            return ok("[]");
        });
        Contracts.ApiRequest listSubjectsRequest = Contracts.buildPublicApiRequest(Contracts.PublicApiOperations.LIST_SUBJECTS);
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .method(HttpMethod.valueOf(listSubjectsRequest.method()), listSubjectsRequest.path())
                .header(HttpHeaders.COOKIE, "la_access_token=token")
                .build());

        controller.proxy(exchange, Mono.empty()).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(requests).hasSize(2);
        assertThat(requests.getFirst().url()).isEqualTo(URI.create("http://identity/api/auth/me"));
        assertThat(requests.getFirst().headers().getFirst(HttpHeaders.COOKIE)).isEqualTo("la_access_token=token");
        assertThat(requests.get(1).url()).isEqualTo(URI.create("http://knowledge" + listSubjectsRequest.path()));
        assertThat(requests.get(1).headers().getFirst("X-Authenticated-User-ID")).isEqualTo("u1");
    }

    @Test
    void authLoginPreservesMultipleSetCookieHeadersForBrowserCookieSession() {
        List<ClientRequest> requests = new ArrayList<>();
        GatewayProxyController controller = controller(requests, request -> Mono.just(ClientResponse
                .create(HttpStatus.OK)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .header(HttpHeaders.SET_COOKIE, "la_access_token=access-token; Path=/; HttpOnly; SameSite=Lax")
                .header(HttpHeaders.SET_COOKIE, "la_refresh_token=refresh-token; Path=/; HttpOnly; SameSite=Lax")
                .body("{\"user\":{\"id\":\"u1\"}}")
                .build()));
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .post("/api/auth/login")
                .body("{\"email\":\"u@example.com\",\"password\":\"StrongerPass123\"}"));

        controller.proxy(exchange, Mono.just("{}".getBytes())).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(requests).hasSize(1);
        assertThat(requests.getFirst().url()).isEqualTo(URI.create("http://identity/api/auth/login"));
        assertThat(exchange.getResponse().getHeaders().get(HttpHeaders.SET_COOKIE))
                .containsExactly(
                        "la_access_token=access-token; Path=/; HttpOnly; SameSite=Lax",
                        "la_refresh_token=refresh-token; Path=/; HttpOnly; SameSite=Lax"
                );
    }

    @Test
    void protectedGeneratedQueryParametersRouteAfterAuthentication() {
        List<ClientRequest> requests = new ArrayList<>();
        GatewayProxyController controller = controller(requests, request -> {
            if (request.url().getHost().equals("identity")) {
                return ok("{\"user\":{\"id\":\"u1\"}}");
            }
            return ok("{\"items\":[]}");
        });
        Map<String, Object> query = new LinkedHashMap<>();
        query.put("subject_id", "computer-network");
        query.put("limit", 10);
        Contracts.ApiRequest masteryRequest = Contracts.buildPublicApiRequest(
                Contracts.PublicApiOperations.KNOWLEDGE_MASTERY,
                Map.of("user_id", "u1"),
                query
        );
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .method(HttpMethod.valueOf(masteryRequest.method()), masteryRequest.path())
                .header(HttpHeaders.AUTHORIZATION, "Bearer token")
                .build());

        controller.proxy(exchange, Mono.empty()).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(requests).hasSize(2);
        assertThat(requests.getFirst().url()).isEqualTo(URI.create("http://identity/api/auth/me"));
        assertThat(requests.get(1).url()).isEqualTo(URI.create("http://mastery" + masteryRequest.path()));
        assertThat(requests.get(1).headers().getFirst("X-Authenticated-User-ID")).isEqualTo("u1");
    }

    @Test
    void publicApiCutoverRoutesReachExpectedServicesAfterAuthentication() {
        List<RouteCase> cases = List.of(
                routeCase(Contracts.PublicApiOperations.CHANGE_PASSWORD, "identity", false),
                routeCase(Contracts.PublicApiOperations.COMPLETE_REGISTER, "identity", false),
                routeCase(Contracts.PublicApiOperations.LEGACY_REGISTER, "identity", false),
                routeCase(Contracts.PublicApiOperations.LOGIN, "identity", false),
                routeCase(Contracts.PublicApiOperations.LOGOUT, "identity", false),
                routeCase(Contracts.PublicApiOperations.ME, "identity", false),
                routeCase(Contracts.PublicApiOperations.REFRESH, "identity", false),
                routeCase(Contracts.PublicApiOperations.SEND_REGISTER_CODE, "identity", false),
                routeCase(Contracts.PublicApiOperations.WECHAT_MINI_LOGIN, "identity", false),
                routeCase(Contracts.PublicApiOperations.WECHAT_MINI_LOGOUT, "identity", false),
                routeCase(Contracts.PublicApiOperations.WECHAT_MINI_REFRESH, "identity", false),
                routeCase(Contracts.PublicApiOperations.STREAM_CHAT, "conversation", true),
                routeCase(Contracts.PublicApiOperations.CHAT_SYNC, "conversation", true),
                routeCase(Contracts.PublicApiOperations.GET_CHAT_JOB, Map.of("job_id", "job-1"), "conversation", true),
                routeCase(Contracts.PublicApiOperations.POLL_CHAT_JOB, Map.of("job_id", "job-1"), "conversation", true),
                routeCase(Contracts.PublicApiOperations.LIST_SESSIONS, Map.of("user_id", "u1"), "conversation", true),
                routeCase(
                        Contracts.PublicApiOperations.DELETE_SESSION,
                        Map.of("user_id", "u1", "session_id", "s1"),
                        "conversation",
                        true
                ),
                routeCase(Contracts.PublicApiOperations.LIST_SUBJECTS, "knowledge", true),
                routeCase(Contracts.PublicApiOperations.CREATE_SUBJECT, "knowledge", true),
                routeCase(Contracts.PublicApiOperations.GET_SUBJECT, Map.of("subject_id", "data-structure"), "knowledge", true),
                routeCase(Contracts.PublicApiOperations.UPDATE_SUBJECT, Map.of("subject_id", "data-structure"), "knowledge", true),
                routeCase(Contracts.PublicApiOperations.DELETE_SUBJECT, Map.of("subject_id", "data-structure"), "knowledge", true),
                routeCase(
                        Contracts.PublicApiOperations.SUBJECT_KNOWLEDGE_STATUS,
                        Map.of("subject_id", "data-structure"),
                        "knowledge",
                        true
                ),
                routeCase(
                        Contracts.PublicApiOperations.GENERATE_SUBJECT_KNOWLEDGE_BASE,
                        Map.of("subject_id", "data-structure"),
                        "knowledge",
                        true
                ),
                routeCase(Contracts.PublicApiOperations.LIST_NOTEBOOKS, "knowledge", true),
                routeCase(Contracts.PublicApiOperations.CREATE_NOTEBOOK, "knowledge", true),
                routeCase(Contracts.PublicApiOperations.GET_NOTEBOOK, Map.of("subject_id", "data-structure"), "knowledge", true),
                routeCase(Contracts.PublicApiOperations.UPDATE_NOTEBOOK, Map.of("subject_id", "data-structure"), "knowledge", true),
                routeCase(Contracts.PublicApiOperations.DELETE_NOTEBOOK, Map.of("subject_id", "data-structure"), "knowledge", true),
                routeCase(
                        Contracts.PublicApiOperations.NOTEBOOK_KNOWLEDGE_STATUS,
                        Map.of("subject_id", "data-structure"),
                        "knowledge",
                        true
                ),
                routeCase(
                        Contracts.PublicApiOperations.GENERATE_NOTEBOOK_KNOWLEDGE_BASE,
                        Map.of("subject_id", "data-structure"),
                        "knowledge",
                        true
                ),
                routeCase(Contracts.PublicApiOperations.UPLOAD_PDF, "knowledge", true),
                routeCase(Contracts.PublicApiOperations.UPLOAD_URLS, "knowledge", true),
                routeCase(Contracts.PublicApiOperations.GET_USER_PROFILE, Map.of("user_id", "u1"), "identity", true),
                routeCase(Contracts.PublicApiOperations.UPDATE_USER_PROFILE, Map.of("user_id", "u1"), "identity", true),
                routeCase(Contracts.PublicApiOperations.PRACTICE_RECOMMENDATIONS, Map.of("user_id", "u1"), "practice", true),
                routeCase(Contracts.PublicApiOperations.LATEST_QUIZ, Map.of("user_id", "u1"), "practice", true),
                routeCase(Contracts.PublicApiOperations.CREATE_PRACTICE_PACK, "practice", true),
                routeCase(Contracts.PublicApiOperations.SUBMIT_PRACTICE_ATTEMPT, "practice", true),
                routeCase(Contracts.PublicApiOperations.USER_MEMORY, Map.of("user_id", "u1"), "mastery", true),
                routeCase(Contracts.PublicApiOperations.KNOWLEDGE_MASTERY, Map.of("user_id", "u1"), "mastery", true),
                routeCase(Contracts.PublicApiOperations.LEARNING_CENTER, Map.of("user_id", "u1"), "mastery", true),
                routeCase(Contracts.PublicApiOperations.GET_MODEL_SETTINGS, "settings", true),
                routeCase(Contracts.PublicApiOperations.UPDATE_MODEL_SETTINGS, "settings", true),
                routeCase(Contracts.PublicApiOperations.MODEL_HEALTH, "settings", true),
                routeCase(Contracts.PublicApiOperations.LANGSMITH_HEALTH, "settings", true)
        );
        List<String> coveredOperationIds = cases.stream()
                .map(routeCase -> routeCase.operation().id())
                .toList();
        List<String> publicOperationIds = Contracts.PublicApiOperations.ALL.stream()
                .map(Contracts.ApiOperation::id)
                .toList();
        assertThat(coveredOperationIds).containsExactlyInAnyOrderElementsOf(publicOperationIds);

        for (RouteCase routeCase : cases) {
            List<ClientRequest> requests = new ArrayList<>();
            GatewayProxyController controller = controller(requests, request -> {
                if (request.url().getHost().equals("identity") && request.url().getPath().equals("/api/auth/me")) {
                    return ok("{\"user\":{\"id\":\"u1\"}}");
                }
                return ok("{}");
            });
            MockServerHttpRequest.BaseBuilder<?> requestBuilder = MockServerHttpRequest
                    .method(routeCase.method(), routeCase.path())
                    .header(HttpHeaders.AUTHORIZATION, "Bearer token")
                    .header("X-Authenticated-User-ID", "spoofed");
            MockServerWebExchange exchange = MockServerWebExchange.from(requestBuilder.build());

            controller.proxy(exchange, requestBody(routeCase.method())).block();

            assertThat(exchange.getResponse().getStatusCode())
                    .describedAs(routeCase.path())
                    .isEqualTo(HttpStatus.OK);
            int targetIndex = routeCase.requiresAuthentication() ? 1 : 0;
            assertThat(requests)
                    .describedAs(routeCase.path())
                    .hasSize(routeCase.requiresAuthentication() ? 2 : 1);
            if (routeCase.requiresAuthentication()) {
                assertThat(requests.getFirst().url())
                        .describedAs(routeCase.path())
                        .isEqualTo(URI.create("http://identity/api/auth/me"));
                assertThat(requests.getFirst().headers())
                        .describedAs(routeCase.path())
                        .doesNotContainKey("X-Authenticated-User-ID");
            }
            ClientRequest forwarded = requests.get(targetIndex);
            assertThat(forwarded.url())
                    .describedAs(routeCase.path())
                    .isEqualTo(URI.create("http://" + routeCase.targetHost() + routeCase.path()));
            assertThat(forwarded.headers().getFirst("X-Authenticated-User-ID"))
                    .describedAs(routeCase.path())
                    .isEqualTo(routeCase.requiresAuthentication() ? "u1" : null);
        }
    }

    @Test
    void generatedContractPathBuilderValidatesDeclaredQueryParameters() {
        assertThat(Contracts.PublicApiOperations.LATEST_QUIZ.pathParameters()).containsExactly("user_id");
        assertThat(Contracts.PublicApiOperations.LATEST_QUIZ.queryParameters()).containsExactly("subject_id");
        assertThat(Contracts.PublicApiOperations.KNOWLEDGE_MASTERY.queryParameters()).containsExactly("limit", "subject_id");
        assertThat(Contracts.PublicApiOperations.PRACTICE_RECOMMENDATIONS.queryParameters()).containsExactly("limit", "subject_id");
        assertThat(Contracts.PublicApiOperations.MODEL_HEALTH.queryParameters()).containsExactly("chat_model");
        assertThat(Contracts.PublicApiOperations.LANGSMITH_HEALTH.queryParameters()).isEmpty();
        assertThat(Contracts.InternalApiOperations.SEARCH_AI_WORKER_PGVECTOR.queryParameters())
                .containsExactly("notebook_id", "query", "top_k", "user_id");
        assertThat(Contracts.buildPath(
                Contracts.PublicApiOperations.LATEST_QUIZ,
                Map.of("user_id", "u1"),
                Map.of("subject_id", "computer-network")
        )).isEqualTo("/users/u1/quiz/latest?subject_id=computer-network");
        assertThat(Contracts.buildPublicApiPath(
                Contracts.PublicApiOperations.LATEST_QUIZ,
                Map.of("user_id", "u1"),
                Map.of("subject_id", "computer-network")
        )).isEqualTo("/api/users/u1/quiz/latest?subject_id=computer-network");
        Contracts.ApiRequest latestQuizRequest = Contracts.buildPublicApiRequest(
                Contracts.PublicApiOperations.LATEST_QUIZ,
                Map.of("user_id", "u1"),
                Map.of("subject_id", "computer-network")
        );
        assertThat(latestQuizRequest.operationId()).isEqualTo("latestQuiz");
        assertThat(latestQuizRequest.method()).isEqualTo("GET");
        assertThat(latestQuizRequest.path()).isEqualTo("/api/users/u1/quiz/latest?subject_id=computer-network");
        assertThat(latestQuizRequest.body()).isNull();
        assertThat(latestQuizRequest.successStatuses()).containsExactly(200);
        assertThat(Contracts.isExpectedSuccessStatus(latestQuizRequest, 200)).isTrue();
        assertThat(Contracts.isExpectedSuccessStatus(latestQuizRequest, 201)).isFalse();
        Map<String, Object> knowledgeMasteryQuery = new LinkedHashMap<>();
        knowledgeMasteryQuery.put("subject_id", "computer-network");
        knowledgeMasteryQuery.put("limit", 25);
        assertThat(Contracts.buildPublicApiRequest(
                Contracts.PublicApiOperations.KNOWLEDGE_MASTERY,
                Map.of("user_id", "u1"),
                knowledgeMasteryQuery
        ).path()).isEqualTo("/api/users/u1/knowledge/mastery?subject_id=computer-network&limit=25");
        Map<String, Object> practiceRecommendationsQuery = new LinkedHashMap<>();
        practiceRecommendationsQuery.put("subject_id", "computer-network");
        practiceRecommendationsQuery.put("limit", 6);
        assertThat(Contracts.buildPublicApiRequest(
                Contracts.PublicApiOperations.PRACTICE_RECOMMENDATIONS,
                Map.of("user_id", "u1"),
                practiceRecommendationsQuery
        ).path()).isEqualTo("/api/users/u1/practice/recommendations?subject_id=computer-network&limit=6");
        assertThat(Contracts.buildPublicApiRequest(
                Contracts.PublicApiOperations.MODEL_HEALTH,
                Map.of(),
                Map.of("chat_model", "gpt-5.4")
        ).path()).isEqualTo("/api/settings/model/health?chat_model=gpt-5.4");
        Map<String, Object> masteryPayload = Map.of(
                "user_id", "u1",
                "payload", Map.of("learning_events", List.of())
        );
        Contracts.ApiRequest masteryRequest = Contracts.buildRequest(
                Contracts.InternalApiOperations.START_MASTERY_EVALUATION,
                Map.of(),
                Map.of(),
                masteryPayload
        );
        assertThat(masteryRequest.operationId()).isEqualTo("startMasteryEvaluation");
        assertThat(masteryRequest.method()).isEqualTo("POST");
        assertThat(masteryRequest.path()).isEqualTo("/internal/conversation/mastery-evaluations");
        assertThat(masteryRequest.body()).isSameAs(masteryPayload);
        assertThat(masteryRequest.successStatuses()).containsExactly(200);

        assertThatThrownBy(() -> Contracts.buildPath(
                Contracts.PublicApiOperations.LATEST_QUIZ,
                Map.of("user_id", "u1", "subject_id", "computer-network"),
                Map.of("subject_id", "computer-network")
        ))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unknown path param subject_id for latestQuiz");

        Map<String, Object> blankUnknownPathParams = new LinkedHashMap<>();
        blankUnknownPathParams.put("user_id", "u1");
        blankUnknownPathParams.put("subject_id", "");
        assertThatThrownBy(() -> Contracts.buildPath(
                Contracts.PublicApiOperations.LATEST_QUIZ,
                blankUnknownPathParams,
                Map.of("subject_id", "computer-network")
        ))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unknown path param subject_id for latestQuiz");

        assertThatThrownBy(() -> Contracts.buildPath(
                Contracts.PublicApiOperations.LATEST_QUIZ,
                Map.of("user_id", ""),
                Map.of("subject_id", "computer-network")
        ))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Missing path param user_id for latestQuiz");

        assertThatThrownBy(() -> Contracts.buildPath(
                Contracts.PublicApiOperations.LATEST_QUIZ,
                Map.of("user_id", "   "),
                Map.of("subject_id", "computer-network")
        ))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Missing path param user_id for latestQuiz");

        assertThatThrownBy(() -> Contracts.buildPath(
                Contracts.PublicApiOperations.LATEST_QUIZ,
                Map.of("user_id", "u1"),
                Map.of("notebook_id", "computer-network")
        ))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unknown query param notebook_id for latestQuiz");

        Map<String, Object> nullUnknownQuery = new LinkedHashMap<>();
        nullUnknownQuery.put("notebook_id", null);
        assertThatThrownBy(() -> Contracts.buildPath(
                Contracts.PublicApiOperations.LATEST_QUIZ,
                Map.of("user_id", "u1"),
                nullUnknownQuery
        ))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unknown query param notebook_id for latestQuiz");
    }

    @Test
    void nonContractPublicNeighborPathReturnsBadGatewayWithoutAuthentication() {
        List<ClientRequest> requests = new ArrayList<>();
        GatewayProxyController controller = controller(requests, request -> ok("{}"));
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .get("/api/chat/jobs/job-1/events")
                .header(HttpHeaders.AUTHORIZATION, "Bearer token")
                .build());

        controller.proxy(exchange, Mono.empty()).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(requests).isEmpty();
        assertGatewayError(exchange, "gateway_route_not_configured");
    }

    @Test
    void nonContractPublicMethodReturnsBadGatewayWithoutAuthentication() {
        List<ClientRequest> requests = new ArrayList<>();
        GatewayProxyController controller = controller(requests, request -> ok("{}"));
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .get("/api/practice/packs")
                .header(HttpHeaders.AUTHORIZATION, "Bearer token")
                .build());

        controller.proxy(exchange, Mono.empty()).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(requests).isEmpty();
        assertGatewayError(exchange, "gateway_route_not_configured");
    }

    @Test
    void undeclaredPublicQueryParameterReturnsBadGatewayWithoutAuthentication() {
        List<ClientRequest> requests = new ArrayList<>();
        GatewayProxyController controller = controller(requests, request -> ok("{}"));
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .get("/api/users/u1/knowledge/mastery?subject_id=computer-network&notebook_id=computer-network")
                .header(HttpHeaders.AUTHORIZATION, "Bearer token")
                .build());

        controller.proxy(exchange, Mono.empty()).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(requests).isEmpty();
        assertGatewayError(exchange, "gateway_route_not_configured");
    }

    @Test
    void nonContractPracticeRootReturnsBadGatewayWithoutAuthentication() {
        List<ClientRequest> requests = new ArrayList<>();
        GatewayProxyController controller = controller(requests, request -> ok("{}"));
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .post("/api/practice")
                .header(HttpHeaders.AUTHORIZATION, "Bearer token")
                .build());

        controller.proxy(exchange, Mono.just("{}".getBytes())).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(requests).isEmpty();
        assertGatewayError(exchange, "gateway_route_not_configured");
    }

    @Test
    void nonContractAuthRootReturnsBadGatewayWithoutForwarding() {
        List<ClientRequest> requests = new ArrayList<>();
        GatewayProxyController controller = controller(requests, request -> ok("{}"));
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .post("/api/auth")
                .header(HttpHeaders.AUTHORIZATION, "Bearer token")
                .build());

        controller.proxy(exchange, Mono.just("{}".getBytes())).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(requests).isEmpty();
        assertGatewayError(exchange, "gateway_route_not_configured");
    }

    @Test
    void protectedPathReturnsUnauthorizedWhenIdentityRejectsSession() {
        List<ClientRequest> requests = new ArrayList<>();
        GatewayProxyController controller = controller(requests, request -> Mono.just(ClientResponse
                .create(HttpStatus.UNAUTHORIZED)
                .body("{\"reason\":\"unauthorized\"}")
                .build()));
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .get("/api/chat/jobs/job-1")
                .build());

        controller.proxy(exchange, Mono.empty()).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(requests).hasSize(1);
        assertGatewayError(exchange, "authentication_required");
    }

    @Test
    void protectedPathReturnsBadGatewayWhenIdentityAuthProbeTransportFails() {
        List<ClientRequest> requests = new ArrayList<>();
        GatewayProxyController controller = controller(
                requests,
                request -> Mono.error(new IllegalStateException("identity unavailable"))
        );
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .get("/api/chat/jobs/job-1")
                .header(HttpHeaders.AUTHORIZATION, "Bearer token")
                .build());

        controller.proxy(exchange, Mono.empty()).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(requests).hasSize(1);
        assertGatewayError(exchange, "identity_auth_unavailable");
    }

    @Test
    void protectedPathReturnsBadGatewayWhenDownstreamTransportFailsAfterAuthentication() {
        List<ClientRequest> requests = new ArrayList<>();
        GatewayProxyController controller = controller(requests, request -> {
            if (request.url().getHost().equals("identity")) {
                return ok("{\"user\":{\"id\":\"u1\"}}");
            }
            return Mono.error(new IllegalStateException("conversation unavailable"));
        });
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .post("/api/chat/sync")
                .header(HttpHeaders.AUTHORIZATION, "Bearer token")
                .build());

        controller.proxy(exchange, Mono.just("{}".getBytes())).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(requests).hasSize(2);
        assertThat(requests.get(1).url()).isEqualTo(URI.create("http://conversation/api/chat/sync"));
        assertGatewayError(exchange, "gateway_upstream_unavailable");
    }

    @Test
    void protectedPathReturnsUnauthorizedWhenAuthMeUsesNonContractSuccessStatus() {
        List<ClientRequest> requests = new ArrayList<>();
        GatewayProxyController controller = controller(requests, request -> Mono.just(ClientResponse
                .create(HttpStatus.CREATED)
                .header(HttpHeaders.CONTENT_TYPE, "application/json")
                .body("{\"user\":{\"id\":\"u1\"}}")
                .build()));
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .get("/api/chat/jobs/job-1")
                .header(HttpHeaders.AUTHORIZATION, "Bearer token")
                .build());

        controller.proxy(exchange, Mono.empty()).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(requests).hasSize(1);
        assertGatewayError(exchange, "authentication_required");
    }

    @Test
    void protectedPathReturnsUnauthorizedWhenAuthEnvelopeMissesUserId() {
        List<ClientRequest> requests = new ArrayList<>();
        GatewayProxyController controller = controller(requests, request -> ok("{\"user\":{\"email\":\"u@example.com\"}}"));
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .post("/api/chat/sync")
                .header(HttpHeaders.AUTHORIZATION, "Bearer token")
                .build());

        controller.proxy(exchange, Mono.just("{}".getBytes())).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(requests).hasSize(1);
        assertThat(requests.getFirst().url()).isEqualTo(URI.create("http://identity/api/auth/me"));
        assertGatewayError(exchange, "authentication_required");
    }

    private GatewayProxyController controller(List<ClientRequest> requests, ExchangeFunction exchangeFunction) {
        WebClient.Builder builder = WebClient.builder().exchangeFunction(request -> {
            requests.add(request);
            return exchangeFunction.exchange(request);
        });
        return new GatewayProxyController(properties, builder);
    }

    private Mono<ClientResponse> ok(String body) {
        return Mono.just(ClientResponse.create(HttpStatus.OK)
                .header(HttpHeaders.CONTENT_TYPE, "application/json")
                .body(body)
                .build());
    }

    private Mono<byte[]> requestBody(HttpMethod method) {
        if (method == HttpMethod.POST || method == HttpMethod.PUT) {
            return Mono.just("{}".getBytes());
        }
        return Mono.empty();
    }

    private void assertGatewayError(MockServerWebExchange exchange, String reason) {
        assertThat(exchange.getResponse().getHeaders().getContentType()).isEqualTo(org.springframework.http.MediaType.APPLICATION_JSON);
        assertThat(bodyMap(exchange))
                .containsEntry("code", reason)
                .containsEntry("reason", reason)
                .containsEntry("detail", reason)
                .containsEntry("error", reason);
    }

    private Map<String, Object> bodyMap(MockServerWebExchange exchange) {
        try {
            return objectMapper.readValue(bodyBytes(exchange), new TypeReference<>() {});
        } catch (IOException exc) {
            throw new AssertionError("response body was not valid JSON", exc);
        }
    }

    private byte[] bodyBytes(MockServerWebExchange exchange) {
        String body = exchange.getResponse().getBodyAsString().block();
        return body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
    }

    private RouteCase routeCase(Contracts.ApiOperation operation, String targetHost, boolean requiresAuthentication) {
        return routeCase(operation, Map.of(), targetHost, requiresAuthentication);
    }

    private RouteCase routeCase(
            Contracts.ApiOperation operation,
            Map<String, ?> params,
            String targetHost,
            boolean requiresAuthentication
    ) {
        return new RouteCase(
                operation,
                HttpMethod.valueOf(operation.method()),
                Contracts.buildPublicApiPath(operation, params),
                targetHost,
                requiresAuthentication
        );
    }

    private record RouteCase(
            Contracts.ApiOperation operation,
            HttpMethod method,
            String path,
            String targetHost,
            boolean requiresAuthentication
    ) {
    }
}

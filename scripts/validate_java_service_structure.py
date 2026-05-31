from __future__ import annotations

from pathlib import Path

import yaml


ROOT = Path(__file__).resolve().parents[1]
JAVA_SERVICES = ROOT / "java-services"

SERVICES = {
    "gateway-service": "gateway",
    "identity-service": "identity",
    "knowledge-service": "knowledge",
    "conversation-service": "conversation",
    "practice-service": "practice",
    "mastery-service": "mastery",
    "settings-service": "settings",
}


class ComposeLoader(yaml.SafeLoader):
    pass


def compose_tag_constructor(loader: ComposeLoader, _tag_suffix: str, node: yaml.Node):
    if isinstance(node, yaml.MappingNode):
        return loader.construct_mapping(node)
    if isinstance(node, yaml.SequenceNode):
        return loader.construct_sequence(node)
    return loader.construct_scalar(node)


ComposeLoader.add_multi_constructor("!", compose_tag_constructor)


def assert_path(path: Path, label: str) -> None:
    if not path.exists():
        raise AssertionError(f"missing {label}: {path.relative_to(ROOT)}")


def assert_contains(path: Path, needle: str, label: str) -> None:
    text = path.read_text(encoding="utf-8")
    if needle not in text:
        raise AssertionError(f"{path.relative_to(ROOT)} missing {label}: {needle}")


def assert_service_layout() -> None:
    assert_path(JAVA_SERVICES / "pom.xml", "java-services parent pom")
    assert_path(JAVA_SERVICES / "Dockerfile.test", "java-services test Dockerfile")
    assert_contains(JAVA_SERVICES / "Dockerfile.test", "# syntax=docker/dockerfile:1.7", "test Dockerfile BuildKit syntax")
    assert_contains(JAVA_SERVICES / "Dockerfile.test", "type=cache,id=learning-java-maven-repository", "test Dockerfile Maven cache mount")
    assert_contains(JAVA_SERVICES / "Dockerfile.test", "sharing=locked", "test Dockerfile locked Maven cache sharing")
    assert_path(JAVA_SERVICES / ".dockerignore", "java-services Docker build ignore file")
    assert_contains(JAVA_SERVICES / ".dockerignore", "**/target/", "Docker build must ignore Maven target directories")
    for service, package_leaf in SERVICES.items():
        service_root = JAVA_SERVICES / service
        assert_path(service_root / "pom.xml", f"{service} pom")
        assert_path(service_root / "Dockerfile", f"{service} Dockerfile")
        assert_contains(service_root / "Dockerfile", "# syntax=docker/dockerfile:1.7", f"{service} BuildKit syntax")
        assert_contains(service_root / "Dockerfile", "type=cache,id=learning-java-maven-repository", f"{service} Maven cache mount")
        assert_contains(service_root / "Dockerfile", "sharing=locked", f"{service} locked Maven cache sharing")
        assert_path(service_root / "src/main/resources/application.yml", f"{service} application config")
        package_root = service_root / "src/main/java/com/learningassistant" / package_leaf
        for layer in ("interfaces", "application"):
            assert_path(package_root / layer, f"{service} {layer} layer")
        if service != "gateway-service":
            for layer in ("domain", "infrastructure"):
                assert_path(package_root / layer, f"{service} {layer} layer")
            assert_path(service_root / "src/main/resources/db/migration", f"{service} Flyway migrations")
        assert_path(service_root / "src/test/java", f"{service} tests")


def assert_compose_services() -> None:
    makefile = (ROOT / "Makefile").read_text(encoding="utf-8")
    for needle in (
        "DOCKER_BUILDKIT=1 docker build --progress=plain",
        "--build-arg JAVA_MAVEN_IMAGE=\"$(JAVA_MAVEN_IMAGE)\"",
        "-f java-services/Dockerfile.test",
    ):
        if needle not in makefile:
            raise AssertionError(f"Makefile check-java-services must use Dockerfile.test BuildKit test path: {needle}")
    base_compose = yaml.load((ROOT / "docker-compose.yml").read_text(encoding="utf-8"), Loader=ComposeLoader)
    compose = yaml.load((ROOT / "docker-compose.java.yml").read_text(encoding="utf-8"), Loader=ComposeLoader)
    base_services = base_compose.get("services") if isinstance(base_compose, dict) else None
    if not isinstance(base_services, dict) or "frontend" not in base_services:
        raise AssertionError("docker-compose.yml must define the frontend service")
    frontend_build = base_services["frontend"].get("build", {})
    if frontend_build.get("context") != ".":
        raise AssertionError("frontend Docker build context must be repo root so generated contracts are available")
    if frontend_build.get("dockerfile") != "frontend/Dockerfile":
        raise AssertionError("frontend Docker build must use frontend/Dockerfile from the repo-root context")
    frontend_dockerfile = (ROOT / "frontend/Dockerfile").read_text(encoding="utf-8")
    if "COPY contracts/generated/typescript /app/contracts/generated/typescript" not in frontend_dockerfile:
        raise AssertionError("frontend Dockerfile must copy generated TypeScript contracts into the image")
    services = compose.get("services") if isinstance(compose, dict) else None
    if not isinstance(services, dict):
        raise AssertionError("docker-compose.java.yml services must be an object")
    for service in [*SERVICES, "rabbitmq", "ai-worker", "frontend"]:
        if service not in services:
            raise AssertionError(f"docker-compose.java.yml missing service {service}")
    frontend_env = services["frontend"].get("environment", [])
    if "INTERNAL_API_BASE=http://gateway-service:8100/api" not in frontend_env:
        raise AssertionError("frontend compose overlay must point INTERNAL_API_BASE at gateway-service")
    frontend_depends = services["frontend"].get("depends_on", {})
    if "gateway-service" not in frontend_depends:
        raise AssertionError("frontend compose overlay must depend on gateway-service")
    if "backend" in frontend_depends:
        raise AssertionError("frontend Java compose overlay must not depend on FastAPI backend")
    ai_worker_env = services["ai-worker"].get("environment", {})
    if "AI_EXCHANGE" in ai_worker_env:
        raise AssertionError("ai-worker compose env must rely on generated AsyncAPI exchange defaults, not AI_EXCHANGE")
    practice_env = services["practice-service"].get("environment", {})
    if practice_env.get("CONVERSATION_SERVICE_URL") != "http://conversation-service:8103":
        raise AssertionError("practice-service compose env must point CONVERSATION_SERVICE_URL at conversation-service")
    mastery_env = services["mastery-service"].get("environment", {})
    if mastery_env.get("CONVERSATION_SERVICE_URL") != "http://conversation-service:8103":
        raise AssertionError("mastery-service compose env must point CONVERSATION_SERVICE_URL at conversation-service")
    gateway_ports = port_bindings(services["gateway-service"])
    if "8100:8100" not in gateway_ports:
        raise AssertionError("gateway-service compose port must publish the gateway API on 8100")
    for service in (
        "rabbitmq",
        "identity-service",
        "knowledge-service",
        "conversation-service",
        "practice-service",
        "mastery-service",
        "settings-service",
        "ai-worker",
    ):
        for binding in port_bindings(services[service]):
            if not binding.startswith("127.0.0.1:"):
                raise AssertionError(f"{service} compose port must be bound to 127.0.0.1 for debug/smoke access: {binding}")


def port_bindings(service: dict) -> list[str]:
    ports = service.get("ports", [])
    if not isinstance(ports, list):
        return []
    return [str(port) for port in ports]


def assert_cross_service_contract_markers() -> None:
    assert_contains(
        JAVA_SERVICES / "knowledge-service/src/main/java/com/learningassistant/knowledge/interfaces/api/KnowledgeController.java",
        '"/subjects/{subject_id}/knowledge/status"',
        "legacy subject knowledge status route",
    )
    assert_contains(
        JAVA_SERVICES / "knowledge-service/src/main/java/com/learningassistant/knowledge/interfaces/api/KnowledgeController.java",
        '"/subjects/{subject_id}/generate"',
        "legacy subject knowledge generation route",
    )
    assert_contains(
        JAVA_SERVICES / "conversation-service/src/main/java/com/learningassistant/conversation/interfaces/api/InternalConversationController.java",
        '@PostMapping("/mastery-evaluations")',
        "internal mastery evaluation trigger",
    )
    assert_contains(
        JAVA_SERVICES / "practice-service/src/main/java/com/learningassistant/practice/infrastructure/mastery/ConversationMasteryEvaluationRequester.java",
        "Contracts.InternalApiOperations.START_MASTERY_EVALUATION",
        "practice to conversation mastery trigger call",
    )
    assert_contains(
        JAVA_SERVICES / "conversation-service/src/main/java/com/learningassistant/conversation/infrastructure/practice/HttpPracticePackRecorder.java",
        "Contracts.InternalApiOperations.PERSIST_GENERATED_PRACTICE_PACK",
        "conversation to practice generated-pack persistence call",
    )
    assert_contains(
        JAVA_SERVICES / "conversation-service/src/main/java/com/learningassistant/conversation/infrastructure/settings/SettingsServiceModelSelectionProvider.java",
        "Contracts.PublicApiOperations.GET_MODEL_SETTINGS",
        "conversation to settings model-selection public route builder",
    )
    assert_contains(
        JAVA_SERVICES / "conversation-service/src/main/java/com/learningassistant/conversation/infrastructure/settings/SettingsServiceModelSelectionProvider.java",
        "Contracts.buildPublicApiRequest(operation)",
        "conversation to settings model-selection generated request builder",
    )
    assert_contains(
        JAVA_SERVICES / "mastery-service/src/main/java/com/learningassistant/mastery/infrastructure/conversation/ConversationMasteryEvaluationRequester.java",
        "Contracts.InternalApiOperations.START_MASTERY_EVALUATION",
        "mastery scheduled trigger to conversation mastery evaluation call",
    )
    assert_contains(
        JAVA_SERVICES / "mastery-service/src/main/java/com/learningassistant/mastery/infrastructure/conversation/MasteryEvaluationTriggerScheduler.java",
        "@Scheduled",
        "scheduled mastery evaluation trigger",
    )
    assert_contains(
        JAVA_SERVICES / "conversation-service/src/main/java/com/learningassistant/conversation/infrastructure/messaging/RabbitAiTaskPublisher.java",
        "Contracts.AiTaskChannels.MASTERY_EVALUATE_REQUEST.routingKey()",
        "mastery evaluate routing key",
    )
    assert_contains(
        JAVA_SERVICES / "conversation-service/src/main/java/com/learningassistant/conversation/infrastructure/messaging/AiMessagingContractDefaults.java",
        "Contracts.aiTaskExchange(Contracts.AiTaskChannels.QA_REQUEST)",
        "generated AsyncAPI exchange default",
    )


def main() -> int:
    assert_service_layout()
    assert_compose_services()
    assert_cross_service_contract_markers()
    print("java service structure ok")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

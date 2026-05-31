JAVA_MAVEN_IMAGE ?= maven:3.9.9-eclipse-temurin-21
BACKEND_PYTHON ?= $(shell if [ -x "$(CURDIR)/backend/.venv313/bin/python" ]; then printf "%s" "$(CURDIR)/backend/.venv313/bin/python"; elif [ -x "$(CURDIR)/backend/.venv/bin/python" ]; then printf "%s" "$(CURDIR)/backend/.venv/bin/python"; else command -v python3; fi)
BACKEND_CHECK_DATABASE_URL ?= postgresql+psycopg://learning_user:learning_password@127.0.0.1:5432/learning_assistant
BACKEND_CHECK_JWT_SECRET_KEY ?= local-check-only-jwt-secret-20260529-at-least-32-bytes
BACKEND_CHECK_APP_ENV ?= development
SMOKE_ROLLBACK_BASE_URL ?= http://127.0.0.1:8002

.PHONY: test-backend test-backend-postgres test-graphs eval-graphs eval-graphs-remote smoke-backend smoke-rollback-backend smoke-java-stack smoke-java-compose-frontend smoke-java-stack-compose smoke-java-cutover-compose smoke-java-cutover-compose-with-rollback smoke-java-stack-local-vector smoke-java-cutover-local smoke-java-cutover-with-rollback smoke-frontend-cutover check-backend-env check-admin-console check-frontend check-weapp check-frontend-cutover test-frontend-cutover-adapters generate-contract-dtos check-generated-contract-dtos check-contracts check-required-refactor-coverage test-ai-worker check-java-services check-java-structure check-java-data-cutover check-java-compose check-refactor check-whitespace check-project

test-backend:
	LANGSMITH_TRACING=false LANGCHAIN_TRACING_V2=false GRAPH_EVAL_LANGSMITH=false $(BACKEND_PYTHON) -m unittest discover -s backend/tests -t .

test-backend-postgres:
	@test -n "$$TEST_DATABASE_URL" || (echo "TEST_DATABASE_URL is required for make test-backend-postgres" >&2; exit 2)
	@case "$$TEST_DATABASE_URL" in *__tests_only__*) echo "TEST_DATABASE_URL must not contain __tests_only__ placeholder" >&2; exit 2;; *) true;; esac
	@case "$$TEST_DATABASE_URL" in postgres://*|postgresql://*|postgresql+psycopg://*) true;; *) echo "TEST_DATABASE_URL must be a PostgreSQL DSN" >&2; exit 2;; esac
	POSTGRES_TEST_STRICT=true LANGSMITH_TRACING=false LANGCHAIN_TRACING_V2=false GRAPH_EVAL_LANGSMITH=false $(BACKEND_PYTHON) -m unittest discover -s backend/tests -t .

test-graphs:
	LANGSMITH_TRACING=false LANGCHAIN_TRACING_V2=false GRAPH_EVAL_LANGSMITH=false $(BACKEND_PYTHON) -m unittest \
		backend.tests.test_agent_graph_contracts \
		backend.tests.test_route_decider \
		backend.tests.test_orchestrator_intent_rules \
		backend.tests.test_child_invokers \
		backend.tests.test_tooling_contracts \
		backend.tests.test_learning_orchestrator_graph \
		backend.tests.test_quiz_request_resolver \
		backend.tests.test_cross_graph_contracts \
		backend.tests.test_graph_persistence_repositories \
		backend.tests.test_graph_facts_backfill \
		backend.tests.test_graph_migrations \
		backend.tests.test_qa_graph_adapter \
		backend.tests.test_qa_graph_runtime_adapter \
		backend.tests.test_question_generation_graph_adapter \
		backend.tests.test_mastery_graph_adapter \
		backend.tests.test_graph_eval_runner \
		backend.tests.test_practice_source_normalization \
		backend.tests.test_practice_graph_facts

eval-graphs:
	cd backend && LANGSMITH_TRACING=false LANGCHAIN_TRACING_V2=false GRAPH_EVAL_LANGSMITH=false $(BACKEND_PYTHON) -m app.orchestration.graphs.eval_runner

eval-graphs-remote:
	cd backend && GRAPH_EVAL_LANGSMITH=true LANGSMITH_TRACING=$${LANGSMITH_TRACING:-true} LANGCHAIN_TRACING_V2=$${LANGCHAIN_TRACING_V2:-true} $(BACKEND_PYTHON) -m app.orchestration.graphs.langsmith_eval --all

smoke-backend:
	cd backend && $(BACKEND_PYTHON) scripts/smoke_backend.py

smoke-rollback-backend:
	docker compose -f docker-compose.yml up -d --build postgres backend
	cd backend && SMOKE_BASE_URL="$(SMOKE_ROLLBACK_BASE_URL)" $(BACKEND_PYTHON) scripts/smoke_backend.py

smoke-java-stack:
	python3 scripts/smoke_java_stack.py

smoke-java-compose-frontend:
	python3 scripts/smoke_java_compose_frontend.py

smoke-java-stack-compose:
	docker compose -f docker-compose.yml -f docker-compose.java.yml up -d --build postgres rabbitmq identity-service knowledge-service conversation-service practice-service mastery-service settings-service gateway-service ai-worker frontend
	JAVA_STACK_SMOKE_STARTUP_TIMEOUT_SECONDS=120 python3 scripts/smoke_java_stack.py
	python3 scripts/smoke_java_compose_frontend.py

smoke-java-cutover-compose: smoke-java-stack-compose smoke-frontend-cutover

smoke-java-cutover-compose-with-rollback: smoke-java-cutover-compose smoke-rollback-backend

smoke-java-stack-local-vector:
	docker compose -f docker-compose.yml -f docker-compose.java.yml -f docker-compose.java.local-vector.yml up -d --build postgres rabbitmq identity-service knowledge-service conversation-service practice-service mastery-service settings-service gateway-service ai-worker
	JAVA_STACK_SMOKE_STARTUP_TIMEOUT_SECONDS=120 JAVA_STACK_SMOKE_REQUIRE_VECTOR=true python3 scripts/smoke_java_stack.py

smoke-java-cutover-local: smoke-java-stack-local-vector smoke-frontend-cutover

smoke-java-cutover-with-rollback: smoke-java-cutover-local smoke-rollback-backend

smoke-frontend-cutover:
	cd frontend && npm run smoke:api-java
	cd frontend-weapp && npm run smoke:api-java

check-backend-env:
	cd backend && BACKEND_CHECK_USE_LOCAL_DEFAULTS=true \
		BACKEND_CHECK_DATABASE_URL="$(BACKEND_CHECK_DATABASE_URL)" \
		BACKEND_CHECK_JWT_SECRET_KEY="$(BACKEND_CHECK_JWT_SECRET_KEY)" \
		BACKEND_CHECK_APP_ENV="$(BACKEND_CHECK_APP_ENV)" \
		$(BACKEND_PYTHON) scripts/check_environment.py

check-admin-console:
	$(BACKEND_PYTHON) -m unittest discover -s backend/tests -t . -p "test_admin*.py"
	$(BACKEND_PYTHON) -m unittest \
		backend.tests.test_public_admin_gated_contract \
		backend.tests.test_public_admin_gated_auth_order_api \
		backend.tests.test_model_config_api \
		backend.tests.test_subjects_admin_api
	cd frontend && npm run test:admin-console
	python3 scripts/validate_frontend_cutover.py
	python3 scripts/validate_java_data_cutover.py
	python3 scripts/validate_refactor_contracts.py

check-frontend:
	cd frontend && npm run test:next-config
	cd frontend && npm run test:chat-proxy
	cd frontend && npm run test:chat-sse
	cd frontend && npm run test:api-cutover
	cd frontend && npm run lint
	cd frontend && npm run build

check-weapp:
	cd frontend-weapp && npm run test:config
	cd frontend-weapp && npm run test:chat-stream
	cd frontend-weapp && npm run test:chat-error-metadata
	cd frontend-weapp && npm run test:chat-stream-integration
	cd frontend-weapp && npm run test:api-cutover
	cd frontend-weapp && npm run typecheck
	cd frontend-weapp && npm run lint
	cd frontend-weapp && ./node_modules/.bin/taro build --type weapp --no-check

check-frontend-cutover:
	python3 scripts/validate_frontend_cutover.py

test-frontend-cutover-adapters:
	cd frontend && npm run test:next-config
	cd frontend && npm run test:chat-proxy
	cd frontend && npm run test:chat-sse
	cd frontend && npm run test:api-cutover
	cd frontend && npm run typecheck
	cd frontend-weapp && npm run test:config
	cd frontend-weapp && npm run test:chat-stream
	cd frontend-weapp && npm run test:chat-error-metadata
	cd frontend-weapp && npm run test:chat-stream-integration
	cd frontend-weapp && npm run test:api-cutover
	cd frontend-weapp && npm run typecheck

generate-contract-dtos:
	python3 scripts/generate_contract_dtos.py

check-generated-contract-dtos:
	python3 scripts/generate_contract_dtos.py --check

check-contracts: check-generated-contract-dtos
	python3 scripts/validate_refactor_contracts.py

check-required-refactor-coverage:
	python3 scripts/validate_required_refactor_coverage.py

test-ai-worker:
	cd ai-worker && python3 -m unittest discover -s tests

check-java-services:
	@if command -v mvn >/dev/null 2>&1; then \
		cd java-services && mvn test; \
	elif command -v docker >/dev/null 2>&1; then \
		echo "mvn not found; building Java service test image with Docker BuildKit Maven cache"; \
		DOCKER_BUILDKIT=1 docker build --progress=plain \
			--build-arg JAVA_MAVEN_IMAGE="$(JAVA_MAVEN_IMAGE)" \
			-f java-services/Dockerfile.test \
			java-services; \
	else \
		echo "mvn and docker not found; skipping Java service compile/tests in this environment"; \
	fi

check-java-structure:
	python3 scripts/validate_java_service_structure.py

check-java-data-cutover:
	python3 scripts/validate_java_data_cutover.py

check-java-compose:
	@if command -v docker >/dev/null 2>&1; then \
		docker compose -f docker-compose.yml -f docker-compose.java.yml config --quiet; \
		docker compose -f docker-compose.yml -f docker-compose.java.yml -f docker-compose.java.local-vector.yml config --quiet; \
	else \
		echo "docker not found; skipping Java compose config check in this environment"; \
	fi

check-refactor: test-backend test-graphs check-contracts check-required-refactor-coverage check-admin-console check-frontend-cutover test-frontend-cutover-adapters test-ai-worker check-java-services check-java-structure check-java-data-cutover check-java-compose check-whitespace

check-whitespace:
	git diff --check

check-project: check-backend-env check-refactor eval-graphs check-frontend check-weapp

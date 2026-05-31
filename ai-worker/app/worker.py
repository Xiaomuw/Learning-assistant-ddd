from __future__ import annotations

import json
import os
from collections.abc import Callable

import pika

from .contracts import AiTaskCommand, AiTaskResult, AiTaskResultStatus
from .generated_contracts import AI_TASK_CHANNELS, AI_TASK_TYPES, ai_task_exchange, ai_task_routing_key
from .knowledge_rebuild import maybe_start_background_rebuilder
from .runtime import dispatch_task
from .vector_search import maybe_start_internal_http_server


EXCHANGE = os.getenv("AI_EXCHANGE", ai_task_exchange("qaRequest"))
RABBITMQ_URL = os.getenv("RABBITMQ_URL", "amqp://guest:guest@localhost:5672/%2F")


def _result_channel_for(request_channel: str) -> str:
    result_channel = request_channel.removesuffix("Request") + "Result"
    if result_channel not in AI_TASK_CHANNELS:
        raise RuntimeError(f"AsyncAPI channel {request_channel} is missing paired result channel {result_channel}")
    return result_channel


REQUEST_BINDINGS = {
    "ai." + ai_task_routing_key(request_channel): (
        ai_task_routing_key(request_channel),
        ai_task_routing_key(_result_channel_for(request_channel)),
    )
    for request_channel in sorted(AI_TASK_CHANNELS)
    if request_channel.endswith("Request")
}

EXPECTED_TASK_TYPE_BY_RESULT_KEY = {
    ai_task_routing_key("qaResult"): AI_TASK_TYPES["QA"],
    ai_task_routing_key("practiceGenerateResult"): AI_TASK_TYPES["PRACTICE_GENERATION"],
    ai_task_routing_key("masteryEvaluateResult"): AI_TASK_TYPES["MASTERY_EVALUATION"],
}


def main() -> None:
    maybe_start_internal_http_server()
    maybe_start_background_rebuilder()
    connection = pika.BlockingConnection(pika.URLParameters(RABBITMQ_URL))
    channel = connection.channel()
    channel.exchange_declare(exchange=EXCHANGE, exchange_type="direct", durable=True)
    channel.exchange_declare(exchange=f"{EXCHANGE}.dlx", exchange_type="direct", durable=True)

    for queue_name, (request_key, result_key) in REQUEST_BINDINGS.items():
        _declare_queue(channel, queue_name)
        _declare_dead_letter_queue(channel, queue_name, request_key)
        channel.queue_bind(queue=queue_name, exchange=EXCHANGE, routing_key=request_key)
        channel.basic_consume(
            queue=queue_name,
            on_message_callback=_callback_for(channel, result_key),
            auto_ack=False,
        )

    channel.basic_qos(prefetch_count=1)
    channel.start_consuming()


def _declare_queue(channel: pika.adapters.blocking_connection.BlockingChannel, queue_name: str) -> None:
    channel.queue_declare(
        queue=queue_name,
        durable=True,
        arguments={"x-dead-letter-exchange": f"{EXCHANGE}.dlx"},
    )


def _declare_dead_letter_queue(
    channel: pika.adapters.blocking_connection.BlockingChannel,
    queue_name: str,
    routing_key: str,
) -> None:
    dead_letter_queue = f"{queue_name}.dlq"
    channel.queue_declare(queue=dead_letter_queue, durable=True)
    channel.queue_bind(queue=dead_letter_queue, exchange=f"{EXCHANGE}.dlx", routing_key=routing_key)


def _callback_for(
    channel: pika.adapters.blocking_connection.BlockingChannel,
    result_key: str,
) -> Callable:
    def handle(_channel, method, _properties, body: bytes) -> None:
        try:
            invalid_command_result = False
            try:
                command = AiTaskCommand.model_validate_json(body)
            except Exception as exc:  # noqa: BLE001 - invalid commands with task_id should settle Java jobs
                result = _failed_result_for_invalid_command(body, exc)
                if result is None:
                    channel.basic_nack(delivery_tag=method.delivery_tag, requeue=False)
                    return
                invalid_command_result = True
            else:
                route_mismatch = _failed_result_for_route_mismatch(command, result_key)
                if route_mismatch is not None:
                    result = route_mismatch
                else:
                    try:
                        result = dispatch_task(command)
                    except Exception as exc:  # noqa: BLE001 - callback boundary should not misclassify runtime faults
                        result = _failed_result_for_runtime_exception(command, exc)
            try:
                _publish_result(channel, result_key, result)
            except Exception:
                channel.basic_nack(delivery_tag=method.delivery_tag, requeue=not invalid_command_result)
                return
            channel.basic_ack(delivery_tag=method.delivery_tag)
        except Exception:
            channel.basic_nack(delivery_tag=method.delivery_tag, requeue=False)

    return handle


def _failed_result_for_route_mismatch(command: AiTaskCommand, result_key: str) -> AiTaskResult | None:
    expected_task_type = EXPECTED_TASK_TYPE_BY_RESULT_KEY.get(result_key)
    actual_task_type = str(command.task_type.value)
    if not expected_task_type or actual_task_type == expected_task_type:
        return None
    result = AiTaskResult.failed(
        command,
        "ai_task_route_mismatch",
        "AI task command task_type did not match the request queue routing key.",
    )
    error = dict(result.error or {})
    error.update(
        {
            "expected_task_type": expected_task_type,
            "actual_task_type": actual_task_type,
            "result_routing_key": result_key,
        }
    )
    metrics = dict(result.metrics)
    metrics.update(
        {
            "policy_guard": "ai_task_route_mismatch",
            "expected_task_type": expected_task_type,
            "actual_task_type": actual_task_type,
            "result_routing_key": result_key,
        }
    )
    return result.model_copy(update={"error": error, "metrics": metrics})


def _failed_result_for_runtime_exception(command: AiTaskCommand, exc: Exception) -> AiTaskResult:
    result = AiTaskResult.failed(command, "workflow_error", "Python AI Worker 未能完成本轮任务。")
    metrics = dict(result.metrics)
    metrics.update(
        {
            "request_id": command.request_id,
            "policy_guard": "ai_task_runtime_exception",
            "error_type": exc.__class__.__name__,
        }
    )
    return result.model_copy(update={"metrics": metrics})


def _failed_result_for_invalid_command(body: bytes, exc: Exception) -> AiTaskResult | None:
    payload = _json_object(body)
    if payload is None:
        return None
    task_id = _text(payload.get("task_id"))
    if not task_id:
        return None
    request_id = _text(payload.get("request_id"))
    return AiTaskResult(
        task_id=task_id,
        status=AiTaskResultStatus.FAILED,
        error={
            "code": "ai_task_contract_violation",
            "reason": "ai_task_contract_violation",
            "error": "AI task command did not match the AsyncAPI contract.",
            "retryable": False,
            "request_id": request_id,
        },
        metrics={
            "request_id": request_id,
            "policy_guard": "ai_task_command_contract",
            "error_type": exc.__class__.__name__,
        },
    )


def _json_object(body: bytes) -> dict | None:
    try:
        value = json.loads(body.decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError):
        return None
    return value if isinstance(value, dict) else None


def _text(value: object) -> str:
    return str(value or "").strip()


def _publish_result(
    channel: pika.adapters.blocking_connection.BlockingChannel,
    result_key: str,
    result: AiTaskResult,
) -> None:
    channel.basic_publish(
        exchange=EXCHANGE,
        routing_key=result_key,
        body=json.dumps(result.model_dump(mode="json"), ensure_ascii=False).encode("utf-8"),
        properties=pika.BasicProperties(content_type="application/json", delivery_mode=2),
    )


if __name__ == "__main__":
    main()

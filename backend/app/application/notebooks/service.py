from __future__ import annotations

from loguru import logger

from app.application.errors import ForbiddenError, NotFoundError, ValidationError
from app.application.notebooks.builtin_seed import build_builtin_seed_payload
from app.infrastructure.db.repositories.subjects import (
    create_subject_record,
    delete_subject_record,
    get_subject_record,
    list_subject_records,
    update_subject_record,
)
from app.services.notebook_knowledge_base import (
    count_notebook_documents,
    delete_notebook_knowledge_base,
    get_notebook_knowledge_status,
    ingest_notebook_documents_with_summary,
)
from app.shared.schemas.contracts import (
    DeleteResult,
    NotebookKnowledgeGenerationResult,
    NotebookKnowledgeStatus,
    NotebookListItem,
    SubjectRecord,
)
from app.shared.schemas.subject import CANONICAL_SUBJECT_IDS, DEFAULT_SUBJECTS, normalize_subject_id


_CANONICAL_SUBJECT_METADATA = {str(item["id"]): item for item in DEFAULT_SUBJECTS}


def _load_notebook_or_404(subject_id: str) -> SubjectRecord:
    normalized_subject_id = normalize_subject_id(subject_id)
    subject = get_subject_record(normalized_subject_id)
    if not subject:
        raise NotFoundError(f"知识库 '{normalized_subject_id}' 不存在")
    return subject


def _count_notebook_documents(subject_id: str) -> int:
    try:
        return count_notebook_documents(subject_id)
    except Exception as exc:
        logger.warning(f"⚠️ 获取文档数失败: {exc}")
        return 0


def list_notebooks() -> list[NotebookListItem]:
    records = {item.id: item for item in list_subject_records()}
    notebooks: list[NotebookListItem] = []
    for subject_id in CANONICAL_SUBJECT_IDS:
        if subject_id not in records:
            continue
        payload = records[subject_id].model_dump()
        payload.update(_CANONICAL_SUBJECT_METADATA.get(subject_id, {}))
        notebooks.append(NotebookListItem.model_validate(payload))
    for item in notebooks:
        item.doc_count = _count_notebook_documents(item.id)
    return notebooks


def get_notebook(subject_id: str) -> NotebookListItem:
    subject = _load_notebook_or_404(subject_id)
    raw_payload = subject.model_dump()
    raw_payload.update(_CANONICAL_SUBJECT_METADATA.get(subject.id, {}))
    payload = NotebookListItem.model_validate(raw_payload)
    payload.doc_count = _count_notebook_documents(payload.id)
    return payload


def list_managed_notebooks() -> list[NotebookListItem]:
    notebooks: list[NotebookListItem] = []
    for subject in list_subject_records():
        raw_payload = subject.model_dump()
        raw_payload.update(_CANONICAL_SUBJECT_METADATA.get(subject.id, {}))
        payload = NotebookListItem.model_validate(raw_payload)
        payload.doc_count = _count_notebook_documents(payload.id)
        notebooks.append(payload)
    return notebooks


def get_knowledge_status(subject_id: str, user_id: str | None = None) -> NotebookKnowledgeStatus:
    subject = _load_notebook_or_404(subject_id)
    return get_notebook_knowledge_status(subject.id, user_id=user_id)


def create_notebook(name: str, icon: str = "📚", description: str = "") -> SubjectRecord:
    raise ForbiddenError("默认知识库由系统维护，暂不支持用户新建 notebook")


def create_managed_notebook(name: str, icon: str = "📚", description: str = "") -> SubjectRecord:
    normalized_name = str(name or "").strip()
    if not normalized_name:
        raise ValidationError("notebook 名称不能为空")
    try:
        return create_subject_record(name=normalized_name, icon=str(icon or "📚"), description=str(description or ""))
    except ValueError as exc:
        raise ValidationError(str(exc)) from exc


def update_notebook(subject_id: str, name: str, icon: str = "📚", description: str = "") -> SubjectRecord:
    raise ForbiddenError("默认知识库由系统维护，暂不支持用户编辑 notebook 信息")


def update_managed_notebook(subject_id: str, name: str, icon: str = "📚", description: str = "") -> SubjectRecord:
    subject = _load_notebook_or_404(subject_id)
    normalized_name = str(name or "").strip()
    if not normalized_name:
        raise ValidationError("notebook 名称不能为空")
    try:
        updated = update_subject_record(
            subject_id=subject.id,
            name=normalized_name,
            icon=str(icon or "📚"),
            description=str(description or ""),
        )
    except ValueError as exc:
        raise ValidationError(str(exc)) from exc
    if updated is None:
        raise NotFoundError(f"知识库 '{subject.id}' 不存在")
    return updated


def delete_notebook(subject_id: str) -> DeleteResult:
    raise ForbiddenError("默认知识库由系统维护，暂不支持用户删除 notebook")


def delete_managed_notebook(subject_id: str) -> DeleteResult:
    subject = _load_notebook_or_404(subject_id)
    delete_notebook_knowledge_base(subject.id)
    deleted = delete_subject_record(subject.id)
    if deleted is None:
        raise NotFoundError(f"知识库 '{subject.id}' 不存在")
    return DeleteResult(message=f"已删除 notebook（学科: {subject.id}）")


def generate_notebook_knowledge_base(subject_id: str) -> NotebookKnowledgeGenerationResult:
    raise ForbiddenError("默认知识库由系统维护，暂不支持用户手动生成知识框架")


def generate_managed_notebook_knowledge_base(subject_id: str) -> NotebookKnowledgeGenerationResult:
    return rebuild_notebook_knowledge_base(subject_id)


def rebuild_notebook_knowledge_base(subject_id: str) -> NotebookKnowledgeGenerationResult:
    subject = _load_notebook_or_404(subject_id)
    texts, metadatas = build_builtin_seed_payload(subject.id)
    if not texts:
        raise ValidationError(f"知识库 '{subject.id}' 暂无可重建的内置 seed 内容")

    delete_notebook_knowledge_base(subject.id)
    summary = ingest_notebook_documents_with_summary(
        subject_id=subject.id,
        user_id=None,
        texts=texts,
        metadatas=metadatas,
    )
    chapter_titles = [
        str(metadata.get("chapter") or "")
        for metadata in metadatas
        if str(metadata.get("chapter") or "").strip()
    ]
    return NotebookKnowledgeGenerationResult(
        subject_id=subject.id,
        subject_name=subject.name,
        chapters=len(chapter_titles),
        total_chunks=int(summary.inserted_chunks),
        chapter_titles=chapter_titles,
        message=f"已重建 notebook 知识库（学科: {subject.id}）",
    )

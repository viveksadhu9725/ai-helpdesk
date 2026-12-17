"""Choosing a category and a priority for a ticket, for the backend."""

from typing import Annotated

from fastapi import APIRouter, Depends

from app.dependencies import provider_for
from app.errors import AI_UNAVAILABLE, ErrorBody
from app.llm.base import LLMProvider
from app.security import require_internal_token
from app.services.classification import FEATURE, Classification, ClassifyRequest, classify

router = APIRouter(
    prefix="/v1",
    tags=["classify"],
    dependencies=[Depends(require_internal_token)],
    responses={
        401: {"model": ErrorBody, "description": "The shared secret was missing or wrong"},
        503: {
            "model": ErrorBody,
            "description": f"The model did not answer, or answered with something that cannot be "
            f"used ({AI_UNAVAILABLE})",
        },
    },
)

#: The model, wrapped so that this feature's calls are recorded as `classify` against the version
#: of `classify_v1.md` that was actually sent.
ClassifierDep = Annotated[LLMProvider, Depends(provider_for(FEATURE))]


@router.post(
    "/classify",
    summary="Which category and priority does this ticket belong to?",
    description=(
        "Answers with one of the categories that were sent, or `null` when none of them fits, "
        "together with a priority, how sure the model is, and a sentence of reasoning for the "
        "agent who sees the suggestion.\n\n"
        "The answer is checked before it is returned: a category that was not offered becomes "
        "`null`, a confidence outside 0-1 is clamped, and an answer that cannot be repaired is a "
        "503 rather than a 200 carrying invented values. Sending an empty list of categories is "
        "legal and is answered without asking a model at all."
    ),
)
async def classify_ticket(request: ClassifyRequest, model: ClassifierDep) -> Classification:
    return await classify(request, model)

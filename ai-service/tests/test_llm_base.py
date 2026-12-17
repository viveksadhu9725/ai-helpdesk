"""What every provider promises: the shape of a call, and the shape of a failure."""

import math

import pytest

from app.llm.base import (
    EMBEDDING_DIMENSIONS,
    LLMError,
    LLMRefusedError,
    LLMTimeoutError,
    LLMTransportError,
    Message,
    fit_to_dimensions,
)


def test_every_failure_is_an_llm_error() -> None:
    # One type to catch at the edge of the service, which is what turns into a 503.
    for error in (LLMTimeoutError("slow"), LLMRefusedError("no"), LLMTransportError("gone")):
        assert isinstance(error, LLMError)


def test_each_kind_of_failure_has_a_name_short_enough_to_record() -> None:
    # The name goes into ai.llm_calls.error, so it has to be a word and not a sentence.
    assert LLMTimeoutError.kind == "timeout"
    assert LLMRefusedError.kind == "refused"
    assert LLMTransportError.kind == "transport"


def test_a_failure_says_what_happened_as_well_as_which_kind_it_is() -> None:
    error = LLMTimeoutError("the model took longer than 20 s")

    assert error.kind == "timeout"
    assert "20 s" in str(error)


def test_a_vector_of_the_right_size_is_kept() -> None:
    vector = [0.5] * EMBEDDING_DIMENSIONS

    fitted = fit_to_dimensions(vector)

    assert len(fitted) == EMBEDDING_DIMENSIONS


def test_every_vector_comes_back_as_a_unit_vector() -> None:
    # The database column is compared by cosine distance. Storing unit vectors keeps that
    # comparison cheap and means two embeddings are always on the same scale.
    fitted = fit_to_dimensions([3.0] + [4.0] + [0.0] * (EMBEDDING_DIMENSIONS - 2))

    assert math.isclose(math.sqrt(sum(value * value for value in fitted)), 1.0, abs_tol=1e-9)


def test_a_longer_vector_is_cut_down_to_the_size_the_database_holds() -> None:
    # Gemini answers with 3072 values by default; both of its embedding models are built so that
    # the first 768 are a usable embedding on their own.
    vector = [1.0] * 3072

    fitted = fit_to_dimensions(vector)

    assert len(fitted) == EMBEDDING_DIMENSIONS


def test_a_shorter_vector_is_refused_rather_than_padded() -> None:
    # Padding would produce a vector of the right length that means something else. A column of
    # 768 numbers that are not an embedding is worse than no embedding at all.
    with pytest.raises(LLMError) as raised:
        fit_to_dimensions([1.0] * 384)

    assert "384" in str(raised.value)
    assert str(EMBEDDING_DIMENSIONS) in str(raised.value)


def test_a_vector_of_nothing_but_zeros_is_refused() -> None:
    # It cannot be made a unit vector, and it is not an embedding of anything.
    with pytest.raises(LLMError):
        fit_to_dimensions([0.0] * EMBEDDING_DIMENSIONS)


def test_a_message_carries_a_role_and_its_text() -> None:
    message = Message(role="user", content="Where is my refund?")

    assert message.role == "user"
    assert message.content == "Where is my refund?"


def test_a_role_no_provider_understands_is_refused() -> None:
    with pytest.raises(ValueError):
        Message(role="moderator", content="hello")  # type: ignore[arg-type]


def test_only_the_answer_of_a_tool_carries_the_tool_s_name() -> None:
    # Ollama needs the name to match a tool result to the call that asked for it; a name on a
    # user's message would be silently ignored, which is how a bug hides.
    assert Message(role="tool", name="get_ticket", content="{}").name == "get_ticket"
    with pytest.raises(ValueError):
        Message(role="user", name="get_ticket", content="hello")


def test_a_vector_holding_something_that_is_not_a_number_is_refused() -> None:
    # Ollama's answer is plain JSON, so a model or a version that puts a null or a string in the
    # list would otherwise reach the arithmetic below and come out as a TypeError - a 500 with a
    # stack trace instead of the 503 this service promises for every provider failure.
    with pytest.raises(LLMError):
        fit_to_dimensions([1.0] * (EMBEDDING_DIMENSIONS - 1) + ["oops"])  # type: ignore[list-item]


def test_a_vector_holding_a_gap_is_refused() -> None:
    with pytest.raises(LLMError):
        fit_to_dimensions([1.0] * (EMBEDDING_DIMENSIONS - 1) + [None])  # type: ignore[list-item]


def test_something_that_is_not_a_vector_at_all_is_refused() -> None:
    # {"embeddings": [null]} reaches this as None, and len(None) is not a failure anybody can
    # read in a log.
    with pytest.raises(LLMError):
        fit_to_dimensions(None)  # type: ignore[arg-type]


def test_a_whole_number_is_still_a_number() -> None:
    # JSON has one number type, so a provider may legitimately send 1 rather than 1.0.
    fitted = fit_to_dimensions([1] * EMBEDDING_DIMENSIONS)

    assert len(fitted) == EMBEDDING_DIMENSIONS

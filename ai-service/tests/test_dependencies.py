"""What a route is handed when it asks for a model."""

import pytest

from app.dependencies import FEATURES_WITHOUT_A_PROMPT, provider_for
from app.llm.base import Feature
from app.llm.fake import FakeProvider
from app.llm.recording import CallRecord


class RecordsInMemory:
    def __init__(self) -> None:
        self.records: list[CallRecord] = []

    async def write(self, record: CallRecord) -> None:
        self.records.append(record)


async def test_a_feature_with_a_prompt_records_the_version_that_was_sent() -> None:
    log = RecordsInMemory()
    model = provider_for("classify")(FakeProvider(), log)

    await model.generate([])

    assert [record.prompt_version for record in log.records] == ["classify_v1"]


async def test_embedding_records_no_prompt_version_because_it_has_no_prompt() -> None:
    log = RecordsInMemory()
    model = provider_for("embed")(FakeProvider(), log)

    await model.embed(["some text"])

    assert [record.prompt_version for record in log.records] == [None]
    assert [record.feature for record in log.records] == ["embed"]


@pytest.mark.parametrize("feature", sorted(FEATURES_WITHOUT_A_PROMPT))
def test_a_feature_listed_as_having_no_prompt_really_has_none(feature: Feature) -> None:
    from app.prompts import prompt_versions

    assert feature not in prompt_versions()

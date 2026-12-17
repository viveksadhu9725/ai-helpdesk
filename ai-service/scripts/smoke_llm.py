"""Ask a real language model four questions, by hand.

Everything in `tests/` runs against the scripted provider, which proves this service's own logic
and proves nothing at all about Gemini or Ollama. This script is the other half: it makes four
real calls - a sentence, JSON that fits a schema, a tool call, and an embedding - and prints what
came back, so that a key, a model name and a quota can be checked before a feature depends on
them.

It is not a test. pytest never collects it (it is not under `tests/`), CI never runs it, and it
costs real quota, which is exactly why it is run on purpose and not by accident.

Run it from `ai-service/`::

    uv run python scripts/smoke_llm.py                 # whatever LLM_PROVIDER says
    uv run python scripts/smoke_llm.py --provider ollama

It reads the same settings as the service, so a `.env` in the repository root is enough. With
nothing configured it says which variable is missing and stops; it never asks for a key and
never prints one.
"""

import argparse
import asyncio
import json
import sys
from pathlib import Path

# Run as a script rather than as part of the package, so make the package importable. uv keeps
# the project installed in its own environment, so this matters only outside `uv run`.
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from app.llm.base import (
    EMBEDDING_DIMENSIONS,
    LLMError,
    LLMProvider,
    Message,
    ToolSpec,
)
from app.llm.provider import build_provider
from app.settings import SettingsError, load_settings

A_TICKET = (
    "I paid the second-term fee on 3 December and the receipt never arrived. "
    "The amount has left my account."
)

CLASSIFICATION = {
    "type": "object",
    "properties": {
        "category": {"type": "string", "enum": ["Billing / Fees", "Technical", "Academics"]},
        "priority": {"type": "string", "enum": ["LOW", "MEDIUM", "HIGH", "URGENT"]},
    },
    "required": ["category", "priority"],
}

A_TOOL = ToolSpec(
    name="get_ticket",
    description="Read one ticket by its number, for example HD-7",
    parameters={
        "type": "object",
        "properties": {"number": {"type": "string", "description": "the ticket number"}},
        "required": ["number"],
    },
)


def tell(headline: str) -> None:
    print(f"\n=== {headline}", flush=True)


async def ask_for_a_sentence(provider: LLMProvider) -> None:
    tell("A sentence")
    result = await provider.generate(
        [
            Message(role="system", content="You answer in one short sentence."),
            Message(role="user", content=f"Summarise this support ticket:\n\n{A_TICKET}"),
        ],
        max_tokens=100,
    )
    print(f"model   {result.model}")
    print(f"tokens  in {result.usage.input_tokens}, out {result.usage.output_tokens}")
    print(f"answer  {result.text}")


async def ask_for_json(provider: LLMProvider) -> None:
    tell("JSON that fits a schema")
    result = await provider.generate(
        [
            Message(role="system", content="Classify the ticket. Answer only with JSON."),
            Message(role="user", content=A_TICKET),
        ],
        json_schema=CLASSIFICATION,
    )
    print(f"answer  {result.text}")
    # The point of the schema: whether what came back can be read at all, which is what every
    # feature from the next task onwards depends on.
    try:
        print(f"parsed  {json.loads(result.text)}")
    except ValueError as error:
        print(f"PARSED  no: {error}")


async def ask_for_a_tool(provider: LLMProvider) -> None:
    tell("A tool call")
    turn = await provider.generate_with_tools(
        [
            Message(role="system", content="Use the tools to answer. Do not guess."),
            Message(role="user", content="What is the status of ticket HD-7?"),
        ],
        [A_TOOL],
    )
    print(f"said    {turn.text!r}")
    for call in turn.tool_calls:
        print(f"wants   {call.name}({call.arguments})")
    if not turn.tool_calls:
        print("WANTS   nothing - this model did not ask for the tool it was offered")


async def ask_for_embeddings(provider: LLMProvider) -> None:
    tell("Embeddings")
    vectors = await provider.embed(["a question about fees", "a question about the hostel"])
    print(f"vectors {len(vectors)}, each {len(vectors[0])} long (expected {EMBEDDING_DIMENSIONS})")
    # Cosine similarity of two unit vectors is their dot product. Two unrelated sentences should
    # not be close; two obviously related ones should. A real model gets this right and the
    # scripted one cannot, which is the difference this script exists to show.
    closeness = sum(a * b for a, b in zip(vectors[0], vectors[1], strict=True))
    print(f"close   {closeness:+.3f} (1 is identical, 0 is unrelated)")


async def smoke(provider: LLMProvider) -> int:
    print(f"Provider  {provider.name}")
    print(f"Models    {provider.chat_model} (chat), {provider.embedding_model} (embedding)")
    print("\nThis makes four real calls and spends real quota.")
    for question in (ask_for_a_sentence, ask_for_json, ask_for_a_tool, ask_for_embeddings):
        try:
            await question(provider)
        except LLMError as error:
            # Carries on: a model with no tool support should not stop the embedding check.
            print(f"FAILED  {type(error).__name__}: {error}")
    print("\nDone.")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Ask a real language model four questions and print what comes back.",
    )
    parser.add_argument(
        "--provider",
        # "fake" is accepted and then refused below, on purpose: somebody who tries it gets the
        # reason it is pointless rather than argparse's "invalid choice".
        choices=["gemini", "ollama", "fake"],
        help="override LLM_PROVIDER for this run",
    )
    arguments = parser.parse_args()

    overrides = {"llm_provider": arguments.provider} if arguments.provider else {}
    try:
        settings = load_settings(**overrides)
    except SettingsError as error:
        # The likely reason this script is being run at all, so the message has to be the useful
        # one: which variable to set. The value is never printed - it may be a key.
        print("Cannot run: this service is not configured for a language model.", file=sys.stderr)
        print(error, file=sys.stderr)
        print(
            "\nSet it in .env in the repository root, or in this shell, and run this again.",
            file=sys.stderr,
        )
        return 1

    if settings.llm_provider == "fake":
        print(
            "LLM_PROVIDER is 'fake', so this would check nothing: the answers are written in "
            "app/llm/fake.py and no model is reached.\n"
            "Set LLM_PROVIDER=gemini (with GEMINI_API_KEY) or LLM_PROVIDER=ollama, or pass "
            "--provider, and run this again.",
            file=sys.stderr,
        )
        return 1

    return asyncio.run(smoke(build_provider(settings)))


if __name__ == "__main__":
    sys.exit(main())

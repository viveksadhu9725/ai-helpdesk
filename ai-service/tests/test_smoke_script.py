"""The manual smoke script: what it does when it cannot do anything.

The script itself makes real calls and costs real quota, so the tests only cover the part that
can be checked without one: that it is never run by accident, and that without a key it says
which variable to set instead of failing somewhere inside an SDK.
"""

import os
import subprocess
import sys
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "scripts" / "smoke_llm.py"
#: Cleared so that a key in the developer's own environment cannot turn these into real calls.
CLEARED = (
    "LLM_PROVIDER",
    "GEMINI_API_KEY",
    "GEMINI_CHAT_MODEL",
    "GEMINI_EMBED_MODEL",
    "OLLAMA_BASE_URL",
    "OLLAMA_CHAT_MODEL",
    "OLLAMA_EMBED_MODEL",
)
ENOUGH_TO_START = {
    "DATABASE_URL": "postgresql://helpdesk:helpdesk@127.0.0.1:5432/helpdesk",
    "INTERNAL_TOKEN": "a-token",
    "BACKEND_URL": "http://localhost:8080",
}


def run(directory: Path, *arguments: str, **environment: str) -> subprocess.CompletedProcess[str]:
    """Run the script in a process whose environment holds only what is given.

    In an empty directory, because a .env beside the service or in the repository root would
    otherwise supply the very key the test is taking away.
    """
    clean = {name: value for name, value in os.environ.items() if name not in CLEARED}
    clean.update(ENOUGH_TO_START)
    clean.update(environment)
    return subprocess.run(
        [sys.executable, str(SCRIPT), *arguments],
        cwd=directory,
        env=clean,
        capture_output=True,
        text=True,
        timeout=120,
        check=False,
    )


def test_the_tests_never_run_it() -> None:
    # It lives outside tests/, which pyproject names as the only place pytest looks. Four real
    # calls on every CI run would be a surprising bill and a flaky build.
    assert SCRIPT.is_file()
    assert "tests" not in SCRIPT.parts


def test_without_a_key_it_says_which_variable_to_set(tmp_path: Path) -> None:
    result = run(tmp_path, "--provider", "gemini")

    assert result.returncode == 1
    assert "GEMINI_API_KEY" in result.stderr
    # Not a stack trace from inside an SDK, which is what a script that just tried it would give.
    assert "Traceback" not in result.stderr


def test_it_never_prints_the_key_it_was_given(tmp_path: Path) -> None:
    # Only the chat model is missing here, so the message is about that - and must not quote
    # the key it did find on its way past.
    result = run(
        tmp_path,
        "--provider",
        "gemini",
        GEMINI_API_KEY="a-key-nobody-should-read",
        GEMINI_EMBED_MODEL="gemini-embedding-2",
    )

    assert result.returncode == 1
    assert "GEMINI_CHAT_MODEL" in result.stderr
    assert "a-key-nobody-should-read" not in result.stderr
    assert "a-key-nobody-should-read" not in result.stdout


def test_it_refuses_to_pretend_with_the_scripted_provider(tmp_path: Path) -> None:
    # Running it against the fake provider would print four answers and check nothing at all,
    # which is worse than refusing: it looks like it worked.
    result = run(tmp_path, "--provider", "fake")

    assert result.returncode == 1
    assert "fake" in result.stderr
    assert "LLM_PROVIDER" in result.stderr


def test_it_says_what_it_is_about_to_do_before_doing_it(tmp_path: Path) -> None:
    # Reaching a model needs a key, so this checks the warning is in the script rather than
    # that it was printed: nothing here is allowed to make a real call.
    source = SCRIPT.read_text(encoding="utf-8")

    assert "real calls" in source
    assert "quota" in source

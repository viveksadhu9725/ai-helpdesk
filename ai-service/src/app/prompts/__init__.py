"""The prompts each feature loads, and which version of each one exists.

A prompt is a file, `<feature>_v<N>.md`, and changing one means adding a new file rather than
editing an old one: the version is recorded against every call in `ai.llm_calls`, so a row from
last week has to still mean what it said. An edited `classify_v1.md` would make every one of
those rows a little bit false.

A feature does not name its own version. It asks for the prompt by feature name with
:func:`load_prompt`, which finds the newest file, and records the version that came back. So the
version in `ai.llm_calls` is the version of the text that was actually sent, rather than a constant
somebody has to remember to change on the day a `_v2` file appears.
"""

import re
from functools import cache
from pathlib import Path
from typing import NamedTuple

#: Where the prompt files live: this package's own folder.
PROMPT_FOLDER = Path(__file__).resolve().parent

#: `classify_v1.md` is version 1 of the `classify` prompt. Anything else in the folder - a
#: README, a draft - is not a prompt and is left alone.
PROMPT_FILE = re.compile(r"^(?P<feature>[a-z_]+)_v(?P<version>\d+)\.md$")


def prompt_versions(folder: Path = PROMPT_FOLDER) -> dict[str, str]:
    """The newest version of each prompt, as `{feature: file stem}`.

    The newest, because that is the one a feature loads; the older files stay for the rows that
    name them. Sorted as numbers, so v10 is newer than v9 rather than older.
    """
    newest: dict[str, int] = {}
    for file in sorted(folder.glob("*.md")) if folder.is_dir() else ():
        found = PROMPT_FILE.match(file.name)
        if found is None:
            continue
        feature = found["feature"]
        version = int(found["version"])
        newest[feature] = max(version, newest.get(feature, 0))
    return {feature: f"{feature}_v{version}" for feature, version in sorted(newest.items())}


class Prompt(NamedTuple):
    """The text of a prompt and the version it came from.

    The two belong together and are handed over together: a feature that read the text from one
    place and the version from another could record a call under a version it did not send, which
    is worse than recording no version at all.
    """

    #: For example `classify_v1`. Written to `ai.llm_calls.prompt_version`.
    version: str
    #: The file's contents, used as the system message.
    text: str


@cache
def load_prompt(feature: str, folder: Path = PROMPT_FOLDER) -> Prompt:
    """The newest version of one feature's prompt.

    Read once and kept, because a prompt file never changes: a new version of a prompt is a new
    file (see the module docstring), so there is nothing here that a restart would not pick up.

    :raises FileNotFoundError: there is no prompt for that feature. A bug rather than a
        configuration problem - the file ships with the service - so it is not dressed up as an
        `LLMError`, which would tell a caller that the model was unavailable.
    """
    version = prompt_versions(folder).get(feature)
    if version is None:
        raise FileNotFoundError(
            f"no prompt file for the feature {feature!r} in {folder}; "
            f"a feature's prompt is {feature}_v1.md, beside this module"
        )
    return Prompt(version=version, text=(folder / f"{version}.md").read_text(encoding="utf-8"))

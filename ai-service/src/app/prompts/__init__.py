"""The prompts each feature loads, and which version of each one exists.

A prompt is a file, `<feature>_v<N>.md`, and changing one means adding a new file rather than
editing an old one: the version is recorded against every call in `ai.llm_calls`, so a row from
last week has to still mean what it said. An edited `classify_v1.md` would make every one of
those rows a little bit false.

There are no prompt files yet - the features that need them start in the next task - and this
reports that honestly rather than inventing a version for something that does not exist.
"""

import re
from pathlib import Path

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

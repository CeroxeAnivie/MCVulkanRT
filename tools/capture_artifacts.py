"""Read capture manifests written by either PowerShell or Python."""

import json


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))

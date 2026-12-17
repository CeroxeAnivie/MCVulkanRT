"""Read UTF-8 capture manifests and their associated artifacts."""

import json


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))

"""JavaScript and the scripts of HTML pages, through Node and the vendored acorn."""

import json
import os

from . import common

SCRIPT = os.path.join(common.HERE, "js_helper", "parse.js")


def parse(root, files):
    request = json.dumps({"root": os.path.abspath(root), "files": files})
    try:
        done = common.run(["node", SCRIPT], input=request)
    except OSError as e:
        error = f"node not found: {e}"
    else:
        if done.returncode == 0:
            return json.loads(done.stdout)
        error = "the JavaScript parser failed: " + done.stderr.strip()[-2000:]
    return {f: {"pieces": [], "errors": [error]} for f in files}

"""Kotlin, through the parser of the Kotlin compiler (kotlin-compiler.jar).

Set CODEMAP_KOTLIN_JAR when the jar is not found by itself."""

import glob
import json
import os
import shutil

from . import common

HELPER = os.path.join(common.HERE, "kotlin_helper", "KotlinPieces.java")


def _jar():
    homes = [os.environ.get("KOTLIN_HOME")]
    kotlinc = shutil.which("kotlinc")
    if kotlinc:
        homes.append(os.path.dirname(os.path.dirname(os.path.realpath(kotlinc))))
    homes += [r"C:\Program Files\Android\Android Studio\plugins\Kotlin\kotlinc",
              "/usr/share/kotlinc", "/snap/kotlin/current",
              "/opt/android-studio/plugins/Kotlin/kotlinc"]
    candidates = [os.environ.get("CODEMAP_KOTLIN_JAR")]
    candidates += [os.path.join(h, "lib", "kotlin-compiler.jar") for h in homes if h]
    candidates += sorted(glob.glob(os.path.expanduser("~/.sdkman/candidates/kotlin/*/lib/kotlin-compiler.jar")))
    return next((c for c in candidates if c and os.path.isfile(c)), None)


def _java():
    home = os.environ.get("JAVA_HOME")
    if home:
        exe = os.path.join(home, "bin", "java.exe" if os.name == "nt" else "java")
        if os.path.isfile(exe):
            return exe
    return shutil.which("java")


def parse(root, files):
    jar, java = _jar(), _java()
    if not jar or not java:
        error = "kotlin-compiler.jar not found (set CODEMAP_KOTLIN_JAR)" if not jar else "java not found"
    else:
        request = "\n".join([os.path.abspath(root)] + files) + "\n"
        done = common.run([java, "-Xss64m", "-cp", jar, HELPER], input=request)
        if done.returncode == 0 and done.stdout.startswith("{"):
            return json.loads(done.stdout)
        error = "the Kotlin helper failed: " + done.stderr.strip()[-2000:]
    return {f: {"pieces": [], "errors": [error]} for f in files}

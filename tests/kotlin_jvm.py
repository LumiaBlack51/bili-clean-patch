"""Run isolated Kotlin tests with the compiler from the project's Gradle distribution."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest


def run_kotlin(sources, main_class, classpath=()):
    cache = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle"))
    dist = cache / "wrapper/dists"
    compiler = next(dist.glob("gradle-8.10.2-*/**/lib/kotlin-compiler-embeddable-1.9.24.jar"), None)
    if compiler is None:
        raise unittest.SkipTest("Run the project's Gradle wrapper once to obtain Kotlin 1.9.24")
    lib = compiler.parent
    with tempfile.TemporaryDirectory() as folder:
        cp = os.pathsep.join(map(str, [lib / "kotlin-stdlib-1.9.24.jar", *classpath]))
        java = ["java", "-Dfile.encoding=UTF-8", "-Xmx768m", "-cp"]
        subprocess.run([*java, str(lib / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                        "-no-stdlib", "-no-reflect", "-classpath", cp, "-jvm-target", "17",
                        "-d", folder, *sources], check=True)
        return subprocess.check_output([*java, folder + os.pathsep + cp, main_class], encoding="utf8")

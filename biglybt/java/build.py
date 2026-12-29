"""Build the Java SDK and the headless BiglyBT bridge with Python 3 and JDK 17."""
import argparse
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile
from urllib.request import urlopen
import zipfile

HERE = Path(__file__).resolve().parent
OUT = HERE / "build"
CORE = "cf85610f8b902c3ee65fb49493ea0b72140353ec"
SYNC = "16237e5b87fcee2408434d8b7f61b9b2ff29bae9"
GSON = ("com/google/code/gson/gson/2.13.2/gson-2.13.2.jar",
        "dd0ce1b55a3ed2080cb70f9c655850cda86c206862310009dcb5e5c95265a5e0")
CLI = ("commons-cli/commons-cli/1.4/commons-cli-1.4.jar",
       "fd3c7c9545a9cdb2051d1f9155c4f76b1e4ac5a57304404a6eedb578ffba7328")


def dependency(artifact):
    path, expected = artifact
    dest = OUT / Path(path).name
    if dest.is_file() and hashlib.sha256(dest.read_bytes()).hexdigest() == expected:
        return dest
    print("Downloading", path, flush=True)
    with urlopen("https://repo.maven.apache.org/maven2/" + path, timeout=60) as reply:
        data = reply.read()
    if hashlib.sha256(data).hexdigest() != expected:
        raise RuntimeError(f"SHA-256 mismatch for {path}")
    dest.write_bytes(data)
    return dest


def checkout(name, revision):
    # Use researchers' existing clones, but never reset or update them.
    root = Path(os.getenv("BIGLYBT_SOURCES", HERE.parents[2] / "upstream"))
    for folder in (root / name, OUT / "sources" / (name + "-" + revision)):
        if (folder / ".git").exists():
            head = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=folder, text=True)
            if head.strip() == revision:
                return folder
    folder = OUT / "sources" / (name + "-" + revision)
    folder.mkdir(parents=True, exist_ok=True)
    subprocess.run(["git", "init", "-q"], cwd=folder, check=True)
    url = f"https://github.com/BiglySoftware/{name}.git"
    subprocess.run(["git", "fetch", "--depth=1", url, revision], cwd=folder, check=True)
    subprocess.run(["git", "-c", "core.longpaths=true", "checkout", "--detach", revision],
                   cwd=folder, check=True)
    return folder


def compile_jar(src, jar, classpath, *, upstream=False, include_resources=False):
    print("Compiling", jar.name, flush=True)
    # Mimic the Java 9+ resource exclusions in BiglyBT's core/pom.xml.
    skip = {"AENameServiceDescriptor.java", "sun.net.spi.nameservice.NameServiceDescriptor"}
    sources = sorted(p for p in src.rglob("*.java") if p.name not in skip)
    with tempfile.TemporaryDirectory(dir=OUT) as tmp:
        classes = Path(tmp) / "classes"
        classes.mkdir()
        args = Path(tmp) / "sources.args"
        with args.open("w", encoding="ascii") as fp:
            for path in sources:
                fp.write('"' + path.relative_to(src).as_posix() + '"\n')
        options = (["-source", "8", "-target", "8", "-encoding", "ISO-8859-1", "-nowarn"]
                   if upstream else ["--release", "17", "-encoding", "UTF-8", "-Xlint:all,-classfile"])
        subprocess.run(["javac", "-J-Xmx2g", "-proc:none", *options, "-d", classes,
                        "-cp", os.pathsep.join(map(str, classpath)), "@" + str(args)],
                       cwd=src, check=True)
        with zipfile.ZipFile(Path(tmp) / jar.name, "w", zipfile.ZIP_DEFLATED) as archive:
            for path in sorted(classes.rglob("*.class")):
                archive.write(path, path.relative_to(classes))
            if include_resources:
                for path in sorted(src.rglob("*")):
                    rel = path.relative_to(src)
                    if (not path.is_file() or path.name in skip or ".git" in rel.parts or
                            path.suffix in {".java", ".class", ".jardesc"} or path.name.startswith(".") or
                            rel.as_posix() == "META-INF/MANIFEST.MF"):
                        continue
                    archive.write(path, rel)
                    for old, lang in (("iw_IL", "he_IL"), ("in_ID", "id_ID")):
                        if path.name == f"MessagesBundle_{old}.properties":
                            archive.write(path, rel.with_name(f"MessagesBundle_{lang}.properties"))
        (Path(tmp) / jar.name).replace(jar)
    return jar


def build(*, sdk_only=False, rebuild=False):
    OUT.mkdir(exist_ok=True)
    gson = dependency(GSON)
    sdk = compile_jar(HERE / "sdk", OUT / "bigly-sdk.jar", [gson])
    if sdk_only:
        return
    cli = dependency(CLI)
    core = OUT / f"biglybt-core-{CORE[:12]}.jar"
    sync = OUT / f"azmsgsync-{SYNC[:12]}.jar"
    if rebuild or not core.is_file():
        compile_jar(checkout("BiglyBT", CORE) / "core" / "src", core, [cli],
                    upstream=True, include_resources=True)
    if rebuild or not sync.is_file():
        compile_jar(checkout("BiglyBT-plugin-azmsgsync", SYNC), sync, [core, cli],
                    upstream=True, include_resources=True)
    compile_jar(HERE / "bridge", OUT / "bigly-bridge.jar", [gson, sdk, cli, core, sync])
    compile_jar(HERE / "test", OUT / "bigly-test.jar", [gson, sdk, cli, core, sync, OUT / "bigly-bridge.jar"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sdk-only", action="store_true", help="build the client without BiglyBT")
    parser.add_argument("--rebuild", action="store_true", help="recompile the pinned upstream dependencies")
    build(**vars(parser.parse_args()))

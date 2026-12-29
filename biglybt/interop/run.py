"""Build the SDK examples, run an isolated cross-language ring, then stop the bridge."""
import argparse
from contextlib import contextmanager
import http.client
import json
import os
from pathlib import Path
import secrets
import shutil
import socket
import subprocess
import sys
import time

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
JAVA = ROOT / "java"
VM = ["java", "-Dfile.encoding=UTF-8", "-cp", str(JAVA / "build" / "*")]
EXE = ".exe" if os.name == "nt" else ""


def commands(output, skip_build):
    cpp = output / "cpp"
    target = output / "cargo"
    go = output / ("interop-go" + EXE)
    if not skip_build:
        output.mkdir(parents=True, exist_ok=True)
        subprocess.run([sys.executable, "build.py"], cwd=JAVA, check=True)
        subprocess.run(["go", "build", "-o", go, "./cmd/interop"], cwd=ROOT / "go", check=True)
        cargo_home = Path(os.environ.get("CARGO_HOME", Path.home() / ".cargo"))
        cargo = shutil.which("cargo") or cargo_home / "bin" / ("cargo" + EXE)
        subprocess.run([cargo, "build", "--locked", "--example", "interop", "--target-dir", target],
                       cwd=ROOT / "rust", check=True)
        configure = ["cmake", "-S", ROOT / "cpp", "-B", cpp]
        if (os.name == "nt" and "CMAKE_GENERATOR" not in os.environ and
                not (cpp / "CMakeCache.txt").exists() and shutil.which("mingw32-make")):
            configure += ["-G", "MinGW Makefiles"]
        subprocess.run(configure, check=True)
        subprocess.run(["cmake", "--build", cpp, "--config", "Release", "--parallel", "2"], check=True)

    # Visual Studio and other multi-config generators add the configuration.
    binary = cpp / ("interop-cpp" + EXE)
    if not binary.is_file():
        binary = cpp / "Release" / binary.name
    return {
        "java": [*VM, "org.pbh.bigly.Interop"],
        "go": [go],
        "rust": [target / "debug" / "examples" / ("interop" + EXE)],
        "cpp": [binary],
    }


def new_endpoint():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    return dict(os.environ, BIGLYBT_PORT=str(port), BIGLYBT_TOKEN=secrets.token_hex(32))


def status(endpoint):
    conn = http.client.HTTPConnection("127.0.0.1", int(endpoint["BIGLYBT_PORT"]), timeout=3)
    try:
        conn.request("POST", "/v1/status", b"{}", {
            "Content-Type": "application/json",
            "Authorization": "Bearer " + endpoint["BIGLYBT_TOKEN"],
        })
        response = conn.getresponse()
        if response.status != 200:
            raise RuntimeError(f"bridge status failed (HTTP {response.status})")
        return json.load(response)["result"]
    finally:
        conn.close()


def wait_ready(process, endpoint, mode):
    deadline = time.monotonic() + 60
    while time.monotonic() < deadline:
        if process.poll() is not None:
            raise RuntimeError(f"{mode} bridge exited with code {process.returncode}")
        try:
            state = status(endpoint)
            if state["mode"] != mode or not state["writable"]:
                raise RuntimeError(f"expected a writable {mode} test bridge")
            if state["ready"]:
                return
        except ConnectionError:
            pass
        time.sleep(0.2)
    raise TimeoutError(f"{mode} bridge did not start")


@contextmanager
def bridges(loopback):
    first = new_endpoint()
    if loopback:
        second = new_endpoint()
        while second["BIGLYBT_PORT"] == first["BIGLYBT_PORT"]:
            second = new_endpoint()
        env = dict(first, BIGLYBT_PORT_B=second["BIGLYBT_PORT"], BIGLYBT_TOKEN_B=second["BIGLYBT_TOKEN"])
        process = subprocess.Popen([sys.executable, "localnet/run.py", "--serve", "--skip-build"],
                                   cwd=ROOT, env=env, stdin=subprocess.PIPE)
    else:
        second = first
        process = subprocess.Popen([*VM, "org.pbh.bigly.Bridge", "memory"], cwd=JAVA, env=first)
    try:
        if loopback:
            wait_ready(process, first, "loopback")
            wait_ready(process, second, "loopback")
        else:
            wait_ready(process, first, "memory")
        yield first, second
    finally:
        if process.poll() is None:
            try:
                if loopback:
                    process.communicate(input=b"\n", timeout=30)
                else:
                    process.terminate()
                    process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()
                raise
    if loopback and process.returncode:
        raise RuntimeError(f"localnet exited with code {process.returncode}")


def handoffs(clients, source, peer):
    """Every writer publishes its own vector, the next language verifies it."""
    languages = list(clients)
    for writer, reader in zip(languages, languages[1:] + languages[:1]):
        print(f"{writer} -> {reader}", flush=True)
        if source is not peer:
            subprocess.run([*clients[reader], "join", writer], env=peer, check=True, timeout=90)
        subprocess.run([*clients[writer], "write", writer], env=source, check=True, timeout=240)
        subprocess.run([*clients[reader], "read", writer], env=peer, check=True, timeout=240)
        subprocess.run([*clients[writer], "cleanup", writer], env=source, check=True, timeout=180)
        source, peer = peer, source


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--build-dir", type=Path, default=HERE / "build",
                        help="output for the three non-Java examples")
    parser.add_argument("--skip-build", action="store_true", help="use the previous build")
    parser.add_argument("--loopback", action="store_true", help="use two isolated BiglyBT nodes with MsgSync")
    args = parser.parse_args()
    clients = commands(args.build_dir.resolve(), args.skip_build)
    with bridges(args.loopback) as (source, peer):
        handoffs(clients, source, peer)
        for endpoint in (source, peer) if args.loopback else (source,):
            if status(endpoint)["rooms"] != 0:
                raise RuntimeError("room subscriptions leaked after cleanup")
    mode = "loopback" if args.loopback else "memory"
    print(f"PASS {mode}: 4 handoffs (DDB, chat, ratings, tags, comments)")


if __name__ == "__main__":
    main()

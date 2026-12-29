"""Start two independent BiglyBT nodes on loopback and verify cross-node SDK operations."""
import argparse
import os
from pathlib import Path
from queue import Empty, Queue
import secrets
import socket
import subprocess
import sys
from tempfile import TemporaryDirectory
from threading import Thread

HERE = Path(__file__).resolve().parent
JAVA = HERE.parent / "java"
JARS = str(JAVA / "build" / "*")


def udp_ports():
    # BiglyBT's IPv4 node ID uses port % 5 for peers sharing the same IP.
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as first:
        first.bind(("127.0.0.1", 0))
        a = first.getsockname()[1]
        while True:
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as second:
                second.bind(("127.0.0.1", 0))
                b = second.getsockname()[1]
            if a % 5 != b % 5:
                return a, b


class Peer:
    def __init__(self, vm, profile, local, remote, env, suffix):
        self.name = profile.name
        self.events = Queue()
        node_env = dict(env, BIGLYBT_PORT=env["BIGLYBT_PORT" + suffix],
                        BIGLYBT_TOKEN=env["BIGLYBT_TOKEN" + suffix])
        node_env.pop("BIGLYBT_PORT_B", None)
        node_env.pop("BIGLYBT_TOKEN_B", None)
        self.proc = subprocess.Popen([*vm, "LocalNode", profile, str(local), str(remote)],
                                     stdin=subprocess.PIPE, stdout=subprocess.PIPE, env=node_env,
                                     cwd=profile.parent, text=True, encoding="utf-8", errors="replace")
        self.thread = Thread(target=self.reader, daemon=True)
        self.thread.start()

    def reader(self):
        for line in self.proc.stdout:
            if line == "BOUND\n" or line.startswith("READY "):
                self.events.put(line.strip())
            else:
                print(f"[{self.name}] {line.rstrip()}", flush=True)
        self.events.put("EXIT")

    def expect(self, event):
        try:
            line = self.events.get(timeout=25)
        except Empty as error:
            raise TimeoutError(f"{self.name} did not report {event}") from error
        if line.split()[0] != event:
            raise RuntimeError(f"{self.name}: expected {event}, got {line}")
        return line

    def connect(self):
        self.proc.stdin.write("connect\n")
        self.proc.stdin.flush()

    def stop(self):
        if self.proc.poll() is None:
            self.proc.stdin.close()
        try:
            self.proc.wait(timeout=8)
        except subprocess.TimeoutExpired:
            self.proc.kill()
            self.proc.wait()
        self.thread.join()
        self.proc.stdout.close()


def run(temp, serve):
    subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-cp", JARS,
                    "-d", temp, HERE / "LocalNode.java", HERE / "LocalProbe.java"], check=True)
    vm = ["java", "-Dfile.encoding=UTF-8", "--add-opens=java.base/java.net=ALL-UNNAMED",
          "-cp", os.pathsep.join([str(temp), JARS])]
    env = os.environ.copy()
    for suffix in ("", "_B"):
        if not serve:
            env["BIGLYBT_PORT" + suffix] = "0"
            env["BIGLYBT_TOKEN" + suffix] = secrets.token_hex(32)
        elif not env.get("BIGLYBT_PORT" + suffix) or not env.get("BIGLYBT_TOKEN" + suffix):
            raise ValueError("--serve requires BIGLYBT_PORT and BIGLYBT_TOKEN for both peers (suffix _B)")
    ports = udp_ports()
    peers = []
    try:
        for i, suffix in enumerate(("", "_B")):
            peers.append(Peer(vm, temp / ("A", "B")[i], ports[i], ports[1-i], env, suffix))
        for peer in peers:
            peer.expect("BOUND")
        for peer in peers:
            peer.connect()
        for peer, suffix in zip(peers, ("", "_B")):
            env["BIGLYBT_PORT" + suffix] = peer.expect("READY").split()[1]
        print("LOCALNET_READY", flush=True)
        if serve:
            sys.stdin.readline()
        else:
            subprocess.run([*vm, "LocalProbe", temp / "probe"], cwd=temp, env=env, check=True, timeout=90)
    finally:
        for peer in peers:
            peer.stop()
    for peer in peers:
        if peer.proc.returncode:
            raise RuntimeError(f"{peer.name} exited with code {peer.proc.returncode}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--skip-build", action="store_true", help="reuse the Java SDK and bridge jars")
    parser.add_argument("--serve", action="store_true", help="run until a line or EOF on stdin")
    args = parser.parse_args()
    if not args.skip_build:
        subprocess.run([sys.executable, "build.py"], cwd=JAVA, check=True)
    with TemporaryDirectory(prefix="bigly-localnet-") as temp:
        run(Path(temp), args.serve)


if __name__ == "__main__":
    main()

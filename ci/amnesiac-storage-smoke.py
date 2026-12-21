"""Disposable NeoForge dedicated-server smoke test; intended for designated CI."""
import json
import os
from pathlib import Path
import secrets
import signal
import socket
import struct
import subprocess
import tempfile
import time


def port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def write(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(data)


def packet(sock, kind, value):
    payload = struct.pack("<ii", 17, kind) + value.encode("utf-8") + b"\x00\x00"
    sock.sendall(struct.pack("<i", len(payload)) + payload)


def receive(stream):
    size, = struct.unpack("<i", stream.read(4))
    assert 10 <= size <= 65536, size
    data = stream.read(size)
    assert len(data) == size
    number, kind = struct.unpack("<ii", data[:8])
    return number, kind, data[8:-2].decode("utf-8", errors="replace")


def command(rcon, password, value):
    with socket.create_connection(("127.0.0.1", rcon), timeout=15) as sock, sock.makefile("rb") as stream:
        packet(sock, 3, password)
        number, kind, _ = receive(stream)
        if kind != 2 and number == 17:
            number, kind, _ = receive(stream)
        assert (number, kind) == (17, 2), "RCON authorization failed"
        packet(sock, 2, value)
        return receive(stream)[2]


def run(stage, game, rcon, password):
    log = game / ("smoke-" + str(stage) + ".log")
    with log.open("wb") as output:
        proc = subprocess.Popen(
            ["gradle", "--no-daemon", "-PcycleSmokeDir=" + str(game), "runServer"],
            stdout=output, stderr=subprocess.STDOUT, start_new_session=True,
        )
        try:
            for _ in range(240):
                if proc.poll() is not None:
                    raise RuntimeError("test server quit during startup")
                if 'Done (' in log.read_text(errors="replace"):
                    break
                time.sleep(1)
            else:
                raise RuntimeError("test server did not start in 240 seconds")
            def ask(text):
                result = command(rcon, password, text)
                print(text, "=>", result, flush=True)
                return result

            for name in ("amnesiac", "smoke_control"):
                realm = "execute in worldcycle:" + name + " run "
                assert "Unknown" not in ask(realm + "forceload add 0 0")
                for _ in range(60):
                    answer = ask(realm + "execute if block 0 80 0 minecraft:air")
                    if "passed" in answer.lower() or "failed" in answer.lower():
                        break
                    time.sleep(1)
                else:
                    raise RuntimeError("test chunk never became available")
                if stage == 1:
                    assert "Changed" in ask(realm + "setblock 0 80 0 minecraft:diamond_block")
                    assert "passed" in ask(realm + "execute if block 0 80 0 minecraft:diamond_block").lower()
                    assert "Changed" in ask(realm + "setblock 1 80 1 minecraft:bell")
                    assert "Summoned" in ask(realm + 'summon minecraft:armor_stand 2 80 2 {Tags:["cycle_smoke"]}')
                else:
                    test_block = "minecraft:diamond_block" if name == "smoke_control" else "minecraft:air"
                    assert "passed" in ask(realm + "execute if block 0 80 0 " + test_block).lower()
            assert "Saved" in ask("save-all flush")
            ask("stop")
            assert proc.wait(timeout=90) == 0
        except Exception:
            print(log.read_text(errors="replace")[-16000:], flush=True)
            raise
        finally:
            if proc.poll() is None:
                os.killpg(proc.pid, signal.SIGTERM)
                try:
                    proc.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    os.killpg(proc.pid, signal.SIGKILL)
                    proc.wait()


def main():
    with tempfile.TemporaryDirectory(prefix="worldcycle-ci-") as directory:
        game = Path(directory)
        rcon, server = port(), port()
        while rcon == server:
            server = port()
        password = secrets.token_hex(16)
        write(game / "eula.txt", "eula=true\n")
        write(game / "server.properties",
              f"server-ip=127.0.0.1\nserver-port={server}\nenable-rcon=true\nrcon.port={rcon}\n"
              f"rcon.password={password}\nview-distance=2\nsimulation-distance=2\n"
              "level-type=minecraft:flat\nspawn-protection=0\n")
        pack = game / "world/datapacks/cycle_smoke"
        write(pack / "pack.mcmeta", json.dumps({"pack": {"pack_format": 48, "description": "Cycle CI only"}}))
        dimension = {"type": "minecraft:overworld", "generator": {"type": "minecraft:flat", "settings": {
            "biome": "minecraft:plains", "layers": [
                {"height": 1, "block": "minecraft:bedrock"},
                {"height": 63, "block": "minecraft:dirt"}
            ], "lakes": False, "features": False, "structure_overrides": []
        }}}
        for name in ("amnesiac", "smoke_control"):
            write(pack / f"data/worldcycle/dimension/{name}.json", json.dumps(dimension))
        run(1, game, rcon, password)
        dimensions = game / "world/dimensions/worldcycle"
        ephemeral = dimensions / "amnesiac"
        control = dimensions / "smoke_control"
        assert not list(ephemeral.rglob("*.mca")), "Amnesiac wrote region data"
        assert list((control / "region").glob("*.mca")), "Control terrain was not persisted"
        assert list((control / "entities").glob("*.mca")), "Control entities were not persisted"
        run(2, game, rcon, password)
        assert not list(ephemeral.rglob("*.mca")), "Amnesiac wrote region data after restart"
        print("Amnesiac region persistence smoke passed; does not test live rollover.")


if __name__ == "__main__":
    main()

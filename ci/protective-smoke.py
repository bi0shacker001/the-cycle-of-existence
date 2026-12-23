"""Run the exact source revision on independent disposable donor/target saves in designated CI."""

from contextlib import contextmanager
import hashlib
import os
from pathlib import Path
import runpy
import secrets
import shutil
import signal
import subprocess
import struct
import uuid
import tempfile
import time

helpers = runpy.run_path(str(Path(__file__).with_name("amnesiac-storage-smoke.py")))
port, write, command = (helpers[name] for name in ("port", "write", "command"))
SEED = "730195505185359899"
CITY = "0 80 0"
EXTERIOR = "3 80 0"
NETHER_CONTROL = "0 80 0"
WHOLE_CITY = "-1 80 0"
WHOLE_CHEST = "-2 80 0"
NEARBY_UNPROTECTED = "-17 80 0"


def await_check(check, passes, seconds, label):
    for _ in range(seconds):
        result = check()
        if passes(result):
            return
        time.sleep(1)
    raise RuntimeError(label + " failed. Last result: " + result)


def check(ask, cmd, expected):
    response = ask(cmd)
    assert expected.casefold() in response.casefold(), (cmd, response)
    return response


@contextmanager
def server(game, label):
    rcon, game_port = port(), port()
    while rcon == game_port:
        game_port = port()
    password = secrets.token_hex(16)
    write(game / "eula.txt", "eula=true\n")
    write(game / "server.properties",
          f"server-ip=127.0.0.1\nserver-port={game_port}\nenable-rcon=true\nrcon.port={rcon}\n"
          f"rcon.password={password}\nlevel-seed={SEED}\nlevel-type=minecraft:flat\n"
          "view-distance=2\nsimulation-distance=2\nspawn-protection=0\nsync-chunk-writes=true\n")
    log = game / (label + ".log")
    with log.open("wb") as output:
        proc = subprocess.Popen(
            ["gradle", "--no-daemon", "-PcycleSmokeDir=" + str(game), "runServer"],
            stdout=output, stderr=subprocess.STDOUT, start_new_session=True,
        )
        try:
            def latest():
                if proc.poll() is not None:
                    raise RuntimeError("Disposable test quit during " + label)
                return log.read_text(errors="replace")[-10000:]
            await_check(latest, lambda lines: "Done (" in lines, 240, label)
            def ask(text):
                result = command(rcon, password, text)
                print(label, text, "=>", result, flush=True)
                return result
            yield ask, log
            check(ask, "save-all flush", "saved")
            ask("stop")
            assert proc.wait(timeout=90) == 0
        except BaseException:
            print(log.read_text(errors="replace")[-26000:], flush=True)
            raise
        finally:
            if proc.poll() is None:
                os.killpg(proc.pid, signal.SIGTERM)
                try:
                    proc.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    os.killpg(proc.pid, signal.SIGKILL)
                    proc.wait()


def in_dim(dim, cmd):
    return "execute in minecraft:" + dim + " run " + cmd


def load(ask, dim, radius=0):
    if radius:
        ask(in_dim(dim, "forceload add -32 -32 47 47"))
    else:
        ask(in_dim(dim, "forceload add 0 0"))
    checks = ((0, 0), (-32, -32), (47, 47)) if radius else ((0, 0),)
    for x, z in checks:
        await_check(lambda: ask(in_dim(dim, f"execute if loaded {x} 80 {z}")),
                    lambda text: "passed" in text.lower(), 90, f"{dim} {x},{z} load")


def block(ask, dim, pos, material):
    return in_dim(dim, f"execute if block {pos} minecraft:{material}")


def native_registry_fixture(world):
    # Actual restart-protection fixture (not a runtime generation
    # requirement). Same on-disk format as tested Java registry store.
    root=world/"worldcycle"
    root.mkdir(parents=True,exist_ok=True)
    uid=uuid.UUID("00000000-0000-0000-0000-000000000042")
    write(root/"authority-world-id",str(uid)+"\n")
    utf=lambda v:struct.pack(">H",len(v))+v.encode("ascii")
    payload=(struct.pack(">I",0x57575031)+uid.bytes+struct.pack(">q",int(SEED))+
             utf("minecraft:overworld")+utf("0"*64)+struct.pack(">iiqi",-64,319,1,1)+
             struct.pack(">ii",-1,0))
    (root/"protected-chunks.bin").write_bytes(payload+hashlib.sha256(payload).digest())


def test(base):
    donor = base / "donor"
    target = base / "target"
    pristine = base / "target-backup"
    restored = base / "target-restored"
    with server(donor, "donor") as (ask, _):
        load(ask, "overworld", radius=2)
        check(ask, block(ask, "overworld", EXTERIOR, "air"), "passed")
    donor_root = donor / "world"
    donor_hash = hashlib.sha256((donor_root / "level.dat").read_bytes()).hexdigest()
    assert list((donor_root / "region").glob("*.mca"))
    write(target / "world/worldcycle.properties",
          "enabled=true\nmode=protective\nintervalMinutes=1440\nlethalCycle=false\n"
          "protected.city=0,80,0,1,80,1\nflushAfterChunks=0\n"
          f"donorWorld={donor_root.resolve()}\ndonorLevelSha256={donor_hash}\n")
    native_registry_fixture(target/"world")
    with server(target, "baseline") as (ask, log):
        await_check(lambda: log.read_text(errors="replace")[-16000:],lambda text:"donorReady=true" in text,60,"Cycle engine startup")
        load(ask, "overworld", radius=2)
        load(ask, "the_nether")
        check(ask, block(ask, "overworld", EXTERIOR, "air"), "passed")
        check(ask, block(ask, "overworld", CITY, "air"), "passed")
        check(ask, "worldcycle status", "Mode=PROTECTIVE")
    shutil.copytree(target, pristine)
    with server(target, "protective") as (ask, log):
        await_check(lambda: log.read_text(errors="replace")[-16000:],lambda text:"donorReady=true" in text,60,"Cycle engine startup")
        load(ask, "overworld", radius=2)
        load(ask, "the_nether")
        check(ask, in_dim("overworld", f"setblock {CITY} minecraft:gold_block"), "changed")
        check(ask, "worldcycle capture city", "Draft captured")
        check(ask, "worldcycle publish city", "baseline published")
        check(ask, in_dim("overworld", f"setblock {CITY} minecraft:diamond_block"), "changed")
        check(ask, in_dim("overworld", "setblock 1 80 1 minecraft:chest{Items:[{Slot:0b,id:\"minecraft:diamond\",count:3}]}"), "changed")
        check(ask, in_dim("overworld", f"setblock {EXTERIOR} minecraft:gold_block"), "changed")
        check(ask, in_dim("overworld", f"setblock {WHOLE_CITY} minecraft:diamond_block"), "changed")
        check(ask, in_dim("overworld", f'setblock {WHOLE_CHEST} minecraft:chest{{Items:[{{Slot:0b,id:"minecraft:diamond",count:3}}]}}'), "changed")
        check(ask, in_dim("overworld", f"setblock {NEARBY_UNPROTECTED} minecraft:gold_block"), "changed")
        check(ask, in_dim("the_nether", f"setblock {NETHER_CONTROL} minecraft:emerald_block"), "changed")
        check(ask, "worldcycle cycle", "Cycle queued")
        await_check(lambda: ask(block(ask,"overworld", EXTERIOR,"air")),
                    lambda text: "passed" in text.lower(), 60, "exterior reset")
        check(ask, block(ask, "overworld", CITY, "diamond_block"), "passed")
        check(ask, block(ask, "overworld", WHOLE_CITY, "diamond_block"), "passed")
        check(ask, in_dim("overworld", f"data get block {WHOLE_CHEST} Items"), "minecraft:diamond")
        check(ask, in_dim("overworld", "data get block 1 80 1 Items"), "minecraft:diamond")
        await_check(lambda: ask(block(ask,"overworld", NEARBY_UNPROTECTED,"air")),
                    lambda text: "passed" in text.lower(), 60, "adjacent negative chunk reset")
        check(ask, block(ask, "the_nether", NETHER_CONTROL, "emerald_block"), "passed")
        check(ask, "save-all flush", "saved")
        check(ask, "worldcycle status", "pending=0")
    with server(target, "reopen") as (ask, _):
        load(ask, "overworld",radius=2)
        check(ask, block(ask, "overworld", EXTERIOR, "air"), "passed")
        check(ask, block(ask, "overworld", CITY, "diamond_block"), "passed")
        check(ask, block(ask, "overworld", WHOLE_CITY, "diamond_block"), "passed")
        check(ask, in_dim("overworld", f"data get block {WHOLE_CHEST} Items"), "minecraft:diamond")
        check(ask, "worldcycle status", "pending=0")
    # Roll back a completely new instance from the stopped pre-test backup.
    shutil.copytree(pristine, restored)
    with server(restored, "rollback") as (ask, _):
        load(ask, "overworld")
        check(ask, block(ask, "overworld", CITY, "air"), "passed")
        check(ask, block(ask, "overworld", EXTERIOR, "air"), "passed")
        check(ask, "worldcycle status", "pending=0")
        assert not (restored / "world/worldcycle/city.published.nbt").exists()
    print("Protective mixed-boundary, whole negative-chunk registry, adjacent reset, BE survival, restart and rollback passed.")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="cycle-protective-ci-") as scratch:
        test(Path(scratch))

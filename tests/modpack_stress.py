import os
import re
import shutil
import socket
import struct
import subprocess
import time

TEST_DIR = os.environ.get("MULTIFORGE_TEST_DIR", "./test-server")
with open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "VERSION")) as _version_file:
    _VERSION = _version_file.read().strip()
MOD_JAR = os.environ.get("MULTIFORGE_MOD_JAR", "./dist/multiforge-1.16.5-%s.jar" % _VERSION)
STAGED_MODPACK = os.environ.get("MULTIFORGE_MODPACK_DIR", os.path.join(TEST_DIR, "staged_modpack"))
JAVA17_BIN = os.environ.get("JAVA17_BIN", "java")
RCON_PORT = int(os.environ.get("RCON_PORT", "25576"))
RCON_PASSWORD = os.environ.get("RCON_PASSWORD", "multiforge-local-test")

JAVA17_CMD = [
    JAVA17_BIN, "-Xms1G", "-Xmx3G",
    "-XX:+UseG1GC",
    "--add-opens=java.base/java.lang=ALL-UNNAMED",
    "--add-opens=java.base/java.util=ALL-UNNAMED",
    "--add-opens=java.base/java.util.jar=ALL-UNNAMED",
    "--add-opens=java.base/java.util.concurrent=ALL-UNNAMED",
    "--add-opens=java.base/java.security=ALL-UNNAMED",
    "--add-opens=java.base/java.lang.invoke=ALL-UNNAMED",
    "--add-opens=java.base/java.nio=ALL-UNNAMED",
    "--add-opens=java.base/java.io=ALL-UNNAMED",
    "--add-opens=java.base/java.net=ALL-UNNAMED",
    "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED",
    "--add-opens=java.base/java.lang.reflect=ALL-UNNAMED",
    "--add-exports=java.base/sun.security.util=ALL-UNNAMED",
    "-DmultiforgeTest=1",
    "-jar", "forge-1.16.5-36.2.39.jar", "nogui"
]


class RconClient:
    def __init__(self, host="127.0.0.1", port=RCON_PORT, pw=RCON_PASSWORD):
        self.s = socket.create_connection((host, port), timeout=30)
        self.req_id = 1
        self._packet(3, pw)

    def _packet(self, ptype, body):
        rid = self.req_id
        self.req_id += 1
        payload = struct.pack("<ii", rid, ptype) + body.encode("utf-8") + b"\x00\x00"
        self.s.sendall(struct.pack("<i", len(payload)) + payload)
        length = struct.unpack("<i", self._recv_exact(4))[0]
        data = self._recv_exact(length)
        return data[8:-2].decode("utf-8", "replace")

    def _recv_exact(self, n):
        buf = bytearray()
        while len(buf) < n:
            chunk = self.s.recv(n - len(buf))
            if not chunk:
                raise EOFError("RCON socket closed")
            buf.extend(chunk)
        return bytes(buf)

    def cmd(self, command):
        return self._packet(2, command)

    def close(self):
        try:
            self.s.close()
        except Exception:
            pass


def write_props():
    with open(os.path.join(TEST_DIR, "server.properties"), "w") as f:
        f.write(
            "server-port=25566\n"
            "enable-rcon=true\n"
            f"rcon.port={RCON_PORT}\n"
            f"rcon.password={RCON_PASSWORD}\n"
            "max-tick-time=60000\n"
            "spawn-protection=0\n"
            "view-distance=8\n"
            "level-type=default\n"
            "level-seed=424242\n"
            "online-mode=false\n"
        )
    with open(os.path.join(TEST_DIR, "eula.txt"), "w") as f:
        f.write("eula=true\n")


def wait_for_rcon(proc, timeout=120):
    t0 = time.time()
    while time.time() - t0 < timeout:
        if proc.poll() is not None:
            raise RuntimeError(f"Server exited early with code {proc.returncode}")
        try:
            rc = RconClient()
            res = rc.cmd("list")
            if "players" in res.lower() or "online" in res.lower():
                return rc, time.time() - t0
            rc.close()
        except Exception:
            pass
        time.sleep(0.5)
    raise TimeoutError("RCON did not become ready in time")


def stop_server(proc, rc=None):
    try:
        if rc is not None:
            rc.cmd("stop")
            rc.close()
    except Exception:
        pass
    try:
        return proc.wait(timeout=45)
    except subprocess.TimeoutExpired:
        proc.kill()
        return proc.wait()


def main():
    write_props()
    w = os.path.join(TEST_DIR, "world")
    if os.path.exists(w):
        shutil.rmtree(w)
    shutil.copytree(os.path.join(TEST_DIR, "world_clean"), w)

    mods_dir = os.path.join(TEST_DIR, "mods")
    shutil.rmtree(mods_dir, ignore_errors=True)
    os.makedirs(mods_dir, exist_ok=True)
    shutil.copy2(MOD_JAR, os.path.join(mods_dir, os.path.basename(MOD_JAR)))
    staged_jars = sorted(f for f in os.listdir(STAGED_MODPACK) if f.endswith(".jar"))
    for jar in staged_jars:
        shutil.copy2(os.path.join(STAGED_MODPACK, jar), os.path.join(mods_dir, jar))

    cfg_dir = os.path.join(TEST_DIR, "config")
    shutil.rmtree(cfg_dir, ignore_errors=True)
    vc_dir = os.path.join(cfg_dir, "voicechat")
    os.makedirs(vc_dir, exist_ok=True)
    with open(os.path.join(vc_dir, "voicechat-server.properties"), "w") as f:
        f.write("port=24466\nbind_address=\n")

    print(f"Loaded {len(staged_jars) + 1} mods: {[os.path.basename(MOD_JAR)] + staged_jars}")

    log_path = os.path.join(TEST_DIR, "modpack_stress.log")
    log_f = open(log_path, "w")
    proc = subprocess.Popen(JAVA17_CMD, cwd=TEST_DIR, stdout=log_f, stderr=subprocess.STDOUT)
    rc = None
    exit_code = -1
    try:
        rc, boot_s = wait_for_rcon(proc)
        print(f"Boot ready on Java 17 in {boot_s:.2f}s")

        status_init = rc.cmd("multiforge status")
        print("--- Initial Status ---")
        print(status_init.strip())
        assert "Java-Parallel-CPU" in status_init, f"Expected Java-Parallel-CPU backend, got: {status_init}"
        assert "Java=17." in status_init, f"Expected Java 17 in status, got: {status_init}"

        rc.cmd("gamerule doMobSpawning false")
        rc.cmd("gamerule doWeatherCycle false")
        rc.cmd("gamerule doDaylightCycle false")
        rc.cmd("time set day")

        # Forceload 4 quadrants around (0,0) so all 4 regions work in parallel
        rc.cmd("forceload add -64 -64 64 64")
        time.sleep(2.0)

        quads = [(-40, 80, -40), (40, 80, -40), (-40, 80, 40), (40, 80, 40)]

        stress_t0 = time.time()

        # Spawn 100 villagers (25 per quadrant)
        for i in range(100):
            qx, qy, qz = quads[i % 4]
            rc.cmd(f"summon minecraft:villager {qx + (i % 5)} {qy} {qz + (i // 20)} {{NoAI:0b}}")
        print("Spawned 100 villagers across 4 spatial regions")

        # Spawn 50 sheep
        for i in range(50):
            qx, qy, qz = quads[i % 4]
            rc.cmd(f"summon minecraft:sheep {qx - 3 + (i % 5)} {qy} {qz + 3} {{NoAI:0b}}")
        print("Spawned 50 sheep")

        # Spawn 400 items (Clumps + Vanilla item ticking)
        for i in range(400):
            qx, qy, qz = quads[i % 4]
            rc.cmd(f'summon minecraft:item {qx + (i % 7) - 3} {qy + 1} {qz - 3} {{Item:{{id:"minecraft:cobblestone",Count:1b}}}}')
        print("Spawned 400 dropped items")

        # Spawn 512 TNTs in 4 batches (128 each) across high air in the 4 quadrants so it stresses physics + explosions safely
        for batch in range(4):
            for i in range(128):
                qx, _, qz = quads[i % 4]
                dx = (i // 4) % 8
                dz = (i // 32) % 4
                rc.cmd(f"summon minecraft:tnt {qx + dx} {110 + (batch * 2)} {qz + dz} {{Fuse:60}}")
            print(f"Spawned TNT batch {batch + 1}/4 (128 TNTs)")
            time.sleep(5.0)
            st = rc.cmd("multiforge status")
            print(f"[T+{time.time() - stress_t0:.1f}s] {st.strip().splitlines()[1]} | {st.strip().splitlines()[2]}")

        # Keep stress running to reach 90+ seconds total
        while time.time() - stress_t0 < 95.0:
            time.sleep(10.0)
            tps_out = rc.cmd("forge tps")
            ow_line = [l for l in tps_out.splitlines() if "overworld" in l.lower()]
            st = rc.cmd("multiforge status")
            lines = st.strip().splitlines()
            print(f"[T+{time.time() - stress_t0:.1f}s] {ow_line[0].strip() if ow_line else ''} | {lines[-1] if lines else ''}")

        final_status = rc.cmd("multiforge status")
        final_regions = rc.cmd("multiforge regions")
        final_tps = rc.cmd("forge tps")
        print("\n--- Final /multiforge status ---")
        print(final_status.strip())
        print("--- Final /multiforge regions ---")
        print(final_regions.strip())
        print("--- Final /forge tps ---")
        for l in final_tps.splitlines():
            if "overworld" in l.lower() or "overall" in l.lower():
                print(l.strip())

        assert "WorkerErrors=0" in final_status, f"Non-zero WorkerErrors: {final_status}"
        assert "TimeoutTrips=0" in final_status, f"Non-zero TimeoutTrips: {final_status}"

        exit_code = stop_server(proc, rc)
        rc = None
        print(f"Clean shutdown exit_code={exit_code}")
        assert exit_code == 0, f"Expected exit_code=0, got {exit_code}"
    finally:
        if rc is not None:
            stop_server(proc, rc)
        elif proc.poll() is None:
            stop_server(proc, None)
        log_f.close()

    with open(log_path, "r", errors="replace") as f:
        log_txt = f.read()

    checks = {
        "MixinError": len(re.findall(r"(MixinApplyError|MixinTransformerError|@Mixin target .* was not found)", log_txt)),
        "AutoCloseableASM": len(re.findall(r"Error loading class: java/lang/AutoCloseable", log_txt)),
        "CME": len(re.findall(r"ConcurrentModificationException", log_txt)),
        "Watchdog": len(re.findall(r"(ServerHangWatchdog|Watching Server)", log_txt)),
        "ArrayIndexOOB": len(re.findall(r"ArrayIndexOutOfBoundsException", log_txt)),
        "SIGSEGV": len(re.findall(r"(SIGSEGV|A fatal error has been detected)", log_txt)),
        "ModernFixLoaded": len(re.findall(r"ModernFix", log_txt)),
        "FerriteCoreLoaded": len(re.findall(r"ferritecore", log_txt, re.I)),
    }
    print("\n--- Log Audit ---")
    for k, v in checks.items():
        print(f"{k}: {v}")

    assert checks["MixinError"] == 0, "Mixin errors detected!"
    assert checks["AutoCloseableASM"] == 0, "AutoCloseable ASM warnings detected!"
    assert checks["CME"] == 0, "ConcurrentModificationException detected!"
    assert checks["Watchdog"] == 0, "Watchdog hang detected!"
    assert checks["ArrayIndexOOB"] == 0, "ArrayIndexOutOfBoundsException detected!"
    assert checks["SIGSEGV"] == 0, "JVM SIGSEGV detected!"
    print("MODPACK_STRESS_PASSED")


if __name__ == "__main__":
    main()

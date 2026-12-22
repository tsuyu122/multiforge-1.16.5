import os, shutil, socket, struct, subprocess, time

TEST_DIR = os.environ.get("MULTIFORGE_TEST_DIR", "./test-server")
with open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "VERSION")) as _version_file:
    _VERSION = _version_file.read().strip()
MOD_JAR = os.environ.get("MULTIFORGE_MOD_JAR", "./dist/multiforge-1.16.5-%s.jar" % _VERSION)
JAVA_BIN = os.environ.get("JAVA21_BIN", "java")
RCON_PORT = int(os.environ.get("RCON_PORT", "25576"))
RCON_PASSWORD = os.environ.get("RCON_PASSWORD", "multiforge-local-test")

JAVA_CMD = [
    JAVA_BIN, "-Xms1G", "-Xmx3G",
    "-XX:+UseZGC", "-XX:+ZGenerational",
    "--enable-preview",
    "--enable-native-access=ALL-UNNAMED",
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

def write_props(view_dist=8):
    with open(os.path.join(TEST_DIR, "server.properties"), "w") as f:
        f.write(
            "server-port=25566\n"
            "enable-rcon=true\n"
            f"rcon.port={RCON_PORT}\n"
            f"rcon.password={RCON_PASSWORD}\n"
            "max-tick-time=60000\n"
            "spawn-protection=0\n"
            f"view-distance={view_dist}\n"
            "level-type=default\n"
            "level-seed=424242\n"
            "online-mode=false\n"
        )
    with open(os.path.join(TEST_DIR, "eula.txt"), "w") as f:
        f.write("eula=true\n")

def wait_for_rcon(proc, timeout=90):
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
        proc.wait(timeout=30)
    except subprocess.TimeoutExpired:
        proc.kill()
        proc.wait()

def reset_world(snapshot_dir):
    w = os.path.join(TEST_DIR, "world")
    if os.path.exists(w):
        shutil.rmtree(w)
    if os.path.exists(snapshot_dir):
        shutil.copytree(snapshot_dir, w)

def rcon_cmd_safe(rc, c):
    return rc.cmd(c)

def prepare_snapshot():
    write_props()
    shutil.rmtree(os.path.join(TEST_DIR, "mods"), ignore_errors=True)
    os.makedirs(os.path.join(TEST_DIR, "mods"), exist_ok=True)
    shutil.rmtree(os.path.join(TEST_DIR, "world"), ignore_errors=True)
    shutil.rmtree(os.path.join(TEST_DIR, "world_clean"), ignore_errors=True)
    log_f = open(os.path.join(TEST_DIR, "prep.log"), "w")
    proc = subprocess.Popen(JAVA_CMD, cwd=TEST_DIR, stdout=log_f, stderr=subprocess.STDOUT)
    rc, boot_s = wait_for_rcon(proc)
    print(f"Snapshot base booted in {boot_s:.2f}s")
    stop_server(proc, rc)
    log_f.close()
    shutil.copytree(os.path.join(TEST_DIR, "world"), os.path.join(TEST_DIR, "world_clean"))
    print("Snapshot world_clean created.")

def run_suite(label, use_multiforge):
    print(f"\n================ {label} ================")
    reset_world(os.path.join(TEST_DIR, "world_clean"))
    mods_dir = os.path.join(TEST_DIR, "mods")
    shutil.rmtree(mods_dir, ignore_errors=True)
    os.makedirs(mods_dir, exist_ok=True)
    shutil.rmtree(os.path.join(TEST_DIR, "config"), ignore_errors=True)
    if use_multiforge:
        shutil.copy2(MOD_JAR, os.path.join(mods_dir, os.path.basename(MOD_JAR)))

    log_path = os.path.join(TEST_DIR, f"bench_{'mf' if use_multiforge else 'stock'}.log")
    log_f = open(log_path, "w")
    proc = subprocess.Popen(JAVA_CMD, cwd=TEST_DIR, stdout=log_f, stderr=subprocess.STDOUT)
    rc = None
    try:
        rc, boot_s = wait_for_rcon(proc)
        print(f"Boot ready in {boot_s:.2f}s")

        rc.cmd("gamerule doMobSpawning false")
        rc.cmd("gamerule doWeatherCycle false")

        if use_multiforge:
            st_final = rcon_cmd_safe(rc, "multiforge status")
            print(st_final)
            print(rc.cmd("multiforge regions"))
            if "WorkerErrors=0" not in st_final or "TimeoutTrips=0" not in st_final:
                raise AssertionError("Non-zero WorkerErrors or TimeoutTrips: " + st_final)
            print(rc.cmd("multiforge reload"))
            print(rc.cmd("multiforge bench 256"))

        # Bench 1: ChunkGen 16x16 = 256 chunks via forge generate + verify completion
        t_cg0 = time.time()
        cg_res = rc.cmd("forceload add 4000 4000 4240 4240")
        # Trigger synchronous chunk load at the corners to measure background executor + chunk load
        rc.cmd("setblock 4000 100 4000 minecraft:stone")
        rc.cmd("setblock 4240 100 4240 minecraft:stone")
        rc.cmd("setblock 4000 100 4240 minecraft:stone")
        rc.cmd("setblock 4240 100 4000 minecraft:stone")
        t_cg = time.time() - t_cg0
        rc.cmd("forceload remove 4000 4000 4240 4240")
        print(f"ChunkGen 16x16 (256 chunks + 4 corner loads): {t_cg:.3f}s | {cg_res.strip()}")

        # Bench 2: 512 TNTs strictly in interior of 4 spatial quadrants (-40..-24) and (20..36) inside forceloaded -64..64
        rc.cmd("forceload add -64 -64 64 64")
        quads = [(-40, -40), (20, -40), (-40, 20), (20, 20)]
        t_sp0 = time.time()
        for qx, qz in quads:
            for i in range(128):
                ox = qx + (i % 8) * 2
                oz = qz + (i // 8) * 2
                rc.cmd(f"summon minecraft:tnt {ox} 115 {oz} {{Fuse:60}}")
        spawn_elapsed = time.time() - t_sp0
        first_chk = rc.cmd("data get entity @e[type=minecraft:tnt,limit=1] Fuse")
        while True:
            chk = rc.cmd("data get entity @e[type=minecraft:tnt,limit=1] Fuse")
            if "No entity was found" in chk:
                break
            if time.time() - t_sp0 > 35:
                rc.cmd("kill @e[type=minecraft:tnt]")
                break
            time.sleep(0.15)
        tnt_wall = time.time() - t_sp0
        tps_tnt = rc.cmd("forge tps")
        print(f"512-TNT Chain: spawn={spawn_elapsed:.2f}s | total_to_detonate={tnt_wall:.2f}s | first_probe={first_chk.strip()}\n{tps_tnt.strip()}")
        if use_multiforge:
            print(rcon_cmd_safe(rc, "multiforge status"))

        # Bench 2B: Heavy 1024-TNT Chain across 4 spatial quadrants
        t_sp1 = time.time()
        for qx, qz in quads:
            for i in range(256):
                ox = qx + (i % 16)
                oz = qz + (i // 16)
                rc.cmd(f"summon minecraft:tnt {ox} 120 {oz} {{Fuse:60}}")
        spawn2_elapsed = time.time() - t_sp1
        while True:
            chk = rc.cmd("data get entity @e[type=minecraft:tnt,limit=1] Fuse")
            if "No entity was found" in chk:
                break
            if time.time() - t_sp1 > 45:
                rc.cmd("kill @e[type=minecraft:tnt]")
                break
            time.sleep(0.15)
        tnt2_wall = time.time() - t_sp1
        tps_tnt2 = rc.cmd("forge tps")
        print(f"1024-TNT Chain: spawn={spawn2_elapsed:.2f}s | total_to_detonate={tnt2_wall:.2f}s\n{tps_tnt2.strip()}")
        if use_multiforge:
            print(rcon_cmd_safe(rc, "multiforge status"))

        # Bench 3: High entity count (480 Items + 160 Arrows + 60 Villagers across 4 quadrants)
        for qx, qz in quads:
            for i in range(120):
                ox = qx + (i % 12)
                oz = qz + (i // 12)
                rc.cmd(f"summon minecraft:item {ox} 110 {oz} {{Item:{{id:\"minecraft:cobblestone\",Count:1b}}}}")
            for i in range(40):
                ox = qx + (i % 8)
                oz = qz + (i // 8)
                rc.cmd(f"summon minecraft:arrow {ox} 112 {oz} {{Motion:[0.0,0.2,0.0]}}")
            for i in range(15):
                ox = qx + (i % 5) * 2
                oz = qz + (i // 5) * 2
                rc.cmd(f"summon minecraft:villager {ox} 110 {oz}")
        time.sleep(6.0)
        tps_ent = rc.cmd("forge tps")
        print(f"700-Entity Mix (480 items + 160 arrows + 60 villagers):\n{tps_ent.strip()}")
        if use_multiforge:
            st_final = rcon_cmd_safe(rc, "multiforge status")
            print(st_final)
            print(rc.cmd("multiforge regions"))
            if "WorkerErrors=0" not in st_final or "TimeoutTrips=0" not in st_final:
                raise AssertionError("Non-zero WorkerErrors or TimeoutTrips: " + st_final)
    finally:
        stop_server(proc, rc)
        log_f.close()

    with open(log_path, "r", errors="replace") as lf:
        txt = lf.read()
    errs = [line for line in txt.splitlines() if "ERROR" in line or "FATAL" in line or "Exception" in line or "Can't keep up" in line]
    print(f"Log diagnostics ({len(errs)} error/overload lines):")
    for line in errs[:15]:
        print("  ", line)

if __name__ == "__main__":
    if not os.path.exists(os.path.join(TEST_DIR, "world_clean")):
        prepare_snapshot()
    run_suite("BASELINE (Stock Forge 1.16.5-36.2.39)", False)
    run_suite("MULTIFORGE (v%s Drop-in Mod)" % _VERSION, True)

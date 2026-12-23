import argparse
import os
import socket
import struct
import sys


def rcon(host: str, port: int, password: str, command: str, timeout: float = 5.0) -> str:
    with socket.create_connection((host, port), timeout=timeout) as sock:
        def send(rid: int, rtype: int, payload: str) -> None:
            data = struct.pack("<ii", rid, rtype) + payload.encode("utf-8") + b"\x00\x00"
            sock.sendall(struct.pack("<i", len(data)) + data)

        def recv_exact(size: int) -> bytes:
            buf = bytearray()
            while len(buf) < size:
                chunk = sock.recv(size - len(buf))
                if not chunk:
                    raise EOFError("RCON connection closed unexpectedly")
                buf.extend(chunk)
            return bytes(buf)

        def recv():
            length = struct.unpack("<i", recv_exact(4))[0]
            data = recv_exact(length)
            rid, rtype = struct.unpack("<ii", data[:8])
            return rid, rtype, data[8:-2].decode("utf-8", "replace")

        send(1, 3, password)
        rid, _, _ = recv()
        if rid == -1:
            raise RuntimeError("RCON authentication failed")

        send(2, 2, command)
        _, _, out = recv()
        parts = [out]
        # Minecraft splits long replies into packets of 4096 characters.
        while len(parts[-1]) >= 4096:
            sock.settimeout(1.0)
            try:
                _, _, more = recv()
            except socket.timeout:
                break
            parts.append(more)
        return "".join(parts)


def main() -> int:
    parser = argparse.ArgumentParser(description="Send a command to a Minecraft server over RCON.")
    parser.add_argument("command", help="Server command to execute (e.g. 'multiforge status')")
    parser.add_argument("--host", default=os.environ.get("RCON_HOST", "127.0.0.1"))
    parser.add_argument("--port", type=int, default=int(os.environ.get("RCON_PORT", "25575")))
    parser.add_argument("--password", default=os.environ.get("RCON_PASSWORD", ""))
    args = parser.parse_args()

    if not args.password:
        print("ERROR: Set RCON_PASSWORD or pass --password.", file=sys.stderr)
        return 1

    print(rcon(args.host, args.port, args.password, args.command))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

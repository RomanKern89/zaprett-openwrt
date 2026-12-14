"""Apply the zaprett Android patch to the vendored zapret tpws sources (idempotent).

The patch adds `--socks-udp-relay=<port>`: a SOCKS5 UDP ASSOCIATE request is answered with
success and BND.ADDR = 127.0.0.1:<port> (the app's own UDP relay), and the control connection
is kept open until the client closes it. tpws itself still relays only TCP; without the option
the behaviour is unchanged (COMMAND NOT SUPPORTED).

Usage: python patch_tpws.py [--check]
"""
from __future__ import annotations

import sys
from pathlib import Path

SRC = Path(__file__).resolve().parent.parent / "third_party" / "zapret" / "tpws"
MARK = b"zaprett-android: socks udp relay"

EDITS: list[tuple[str, bytes, bytes]] = [
    (
        "tpws_conn.h",
        b"\t\tS_WAIT_CONNECTION,\n\t\tS_TCP\n",
        b"\t\tS_WAIT_CONNECTION,\n\t\tS_UDP_ASSOC, // zaprett-android: socks udp relay\n\t\tS_TCP\n",
    ),
    (
        "params.h",
        b"\tbool no_resolve;\n",
        b"\tbool no_resolve;\n\tuint16_t socks_udp_port; // zaprett-android: socks udp relay\n",
    ),
    (
        "tpws.c",
        b"\tIDX_NO_RESOLVE,\n",
        b"\tIDX_NO_RESOLVE,\n\tIDX_SOCKS_UDP_RELAY, // zaprett-android: socks udp relay\n",
    ),
    (
        "tpws.c",
        b'\t[IDX_NO_RESOLVE] = {"no-resolve", no_argument, 0, 0},\n',
        b'\t[IDX_NO_RESOLVE] = {"no-resolve", no_argument, 0, 0},\n'
        b'\t[IDX_SOCKS_UDP_RELAY] = {"socks-udp-relay", required_argument, 0, 0}, // zaprett-android: socks udp relay\n',
    ),
    (
        "tpws.c",
        b"\t\tcase IDX_NO_RESOLVE:\n\t\t\tparams.no_resolve = true;\n\t\t\tbreak;\n",
        b"\t\tcase IDX_NO_RESOLVE:\n\t\t\tparams.no_resolve = true;\n\t\t\tbreak;\n"
        b"\t\tcase IDX_SOCKS_UDP_RELAY: // zaprett-android: socks udp relay\n"
        b"\t\t\t{\n"
        b"\t\t\t\tint p = atoi(optarg);\n"
        b"\t\t\t\tif (p<1 || p>65535)\n"
        b"\t\t\t\t{\n"
        b"\t\t\t\t\tDLOG_ERR(\"bad value for socks-udp-relay\\n\");\n"
        b"\t\t\t\t\texit_clean(1);\n"
        b"\t\t\t\t}\n"
        b"\t\t\t\tparams.socks_udp_port = (uint16_t)p;\n"
        b"\t\t\t}\n"
        b"\t\t\tbreak;\n",
    ),
    (
        "tpws.c",
        b'\t\t" --no-resolve\\t\\t\\t\\t; disable socks5 remote dns ability\\n"\n',
        b'\t\t" --no-resolve\\t\\t\\t\\t; disable socks5 remote dns ability\\n"\n'
        b'\t\t" --socks-udp-relay=<port>\\t\\t; answer socks5 UDP ASSOCIATE with 127.0.0.1:<port> (zaprett-android: socks udp relay)\\n"\n',
    ),
    (
        "tpws_conn.c",
        b"\t\t\t\t\t\tif (m->cmd!=S5_CMD_CONNECT)\n\t\t\t\t\t\t{\n\t\t\t\t\t\t\t// BIND and UDP are not supported\n",
        b"\t\t\t\t\t\tif (m->cmd==S5_CMD_UDP_ASSOC && params.socks_udp_port) // zaprett-android: socks udp relay\n"
        b"\t\t\t\t\t\t{\n"
        b"\t\t\t\t\t\t\ts5_rep r;\n"
        b"\t\t\t\t\t\t\tmemset(&r,0,sizeof(r));\n"
        b"\t\t\t\t\t\t\tr.ver = 5;\n"
        b"\t\t\t\t\t\t\tr.rep = S5_REP_OK;\n"
        b"\t\t\t\t\t\t\tr.atyp = S5_ATYP_IP4;\n"
        b"\t\t\t\t\t\t\tr.d4.addr.s_addr = htonl(INADDR_LOOPBACK);\n"
        b"\t\t\t\t\t\t\tr.d4.port = htons(params.socks_udp_port);\n"
        b"\t\t\t\t\t\t\tif (send(conn->fd,&r,sizeof(r),MSG_DONTWAIT)!=sizeof(r)) return false;\n"
        b"\t\t\t\t\t\t\tconn->socks_state=S_UDP_ASSOC;\n"
        b"\t\t\t\t\t\t\tDBGPRINT(\"socks5 udp associate -> 127.0.0.1:%u\\n\", params.socks_udp_port);\n"
        b"\t\t\t\t\t\t\treturn true;\n"
        b"\t\t\t\t\t\t}\n"
        b"\t\t\t\t\t\tif (m->cmd!=S5_CMD_CONNECT)\n\t\t\t\t\t\t{\n\t\t\t\t\t\t\t// BIND and UDP are not supported\n",
    ),
    (
        "tpws_conn.c",
        b"\t\t\t\tcase S_WAIT_RESOLVE:\n\t\t\t\t\tDBGPRINT(\"socks received message while in S_WAIT_RESOLVE. hanging up\\n\");\n",
        b"\t\t\t\tcase S_UDP_ASSOC: // zaprett-android: socks udp relay\n"
        b"\t\t\t\t\treturn true; // control connection: ignore data, keep until the client closes it\n"
        b"\t\t\t\tcase S_WAIT_RESOLVE:\n\t\t\t\t\tDBGPRINT(\"socks received message while in S_WAIT_RESOLVE. hanging up\\n\");\n",
    ),
]


def main() -> int:
    check_only = "--check" in sys.argv
    changed = 0
    for name, old, new in EDITS:
        p = SRC / name
        raw = p.read_bytes()
        data = raw.replace(b"\r\n", b"\n")
        if new in data:
            continue
        if data.count(old) != 1:
            print(f"[error] {name}: anchor found {data.count(old)} times")
            return 1
        if check_only:
            print(f"[check] {name}: patch not applied")
            return 1
        data = data.replace(old, new)
        tmp = p.with_suffix(p.suffix + ".tmp")
        tmp.write_bytes(data)
        tmp.replace(p)
        changed += 1
    total = sum((SRC / n).read_bytes().count(MARK) for n in {e[0] for e in EDITS})
    print(f"patched {changed} place(s); markers present: {total}")
    return 0 if total == 8 else 1


if __name__ == "__main__":
    sys.exit(main())

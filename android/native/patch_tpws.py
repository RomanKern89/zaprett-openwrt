"""Apply the zaprett Android patch to the vendored zapret tpws sources (idempotent).

The patch adds `--socks-udp-relay=<port>`: a SOCKS5 UDP ASSOCIATE request is answered with
success and BND.ADDR = 127.0.0.1:<port> (the app's own UDP relay), and the control connection
is kept open until the client closes it. tpws itself still relays only TCP; without the option
the behaviour is unchanged (COMMAND NOT SUPPORTED).

`--socks-tg-bridge=<port>`: a SOCKS5 connection to a Telegram address (given as an address, not a name)
goes to 127.0.0.1:<port>, preceded by a header with the original destination.

`--socks-dns=<port>`: SOCKS5 host names are resolved by the app on 127.0.0.1:<port>; if it does not
answer, getaddrinfo is used as before.

Usage: python patch_tpws.py [--check]
"""
from __future__ import annotations

import sys
from pathlib import Path

SRC = Path(__file__).resolve().parent.parent / "third_party" / "zapret" / "tpws"
MARK = b"zaprett-android: "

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
    # ---- zaprett-android: telegram bridge ---------------------------------------------------
    (
        "tpws_conn.h",
        b"\tbool remote; // false - accepted, true - connected\n",
        b"\tbool remote; // false - accepted, true - connected\n"
        b"\tbool tg_bridge; // zaprett-android: telegram bridge (remote leg goes to the app)\n",
    ),
    (
        "params.h",
        b"\tuint16_t socks_udp_port; // zaprett-android: socks udp relay\n",
        b"\tuint16_t socks_udp_port; // zaprett-android: socks udp relay\n"
        b"\tuint16_t socks_tg_port; // zaprett-android: telegram bridge\n"
        b"\tuint16_t socks_dns_port; // zaprett-android: app dns\n",
    ),
    (
        "tpws.c",
        b"\tIDX_SOCKS_UDP_RELAY, // zaprett-android: socks udp relay\n",
        b"\tIDX_SOCKS_UDP_RELAY, // zaprett-android: socks udp relay\n"
        b"\tIDX_SOCKS_TG_BRIDGE, // zaprett-android: telegram bridge\n"
        b"\tIDX_SOCKS_DNS, // zaprett-android: app dns\n",
    ),
    (
        "tpws.c",
        b'\t[IDX_SOCKS_UDP_RELAY] = {"socks-udp-relay", required_argument, 0, 0}, // zaprett-android: socks udp relay\n',
        b'\t[IDX_SOCKS_UDP_RELAY] = {"socks-udp-relay", required_argument, 0, 0}, // zaprett-android: socks udp relay\n'
        b'\t[IDX_SOCKS_TG_BRIDGE] = {"socks-tg-bridge", required_argument, 0, 0}, // zaprett-android: telegram bridge\n'
        b'\t[IDX_SOCKS_DNS] = {"socks-dns", required_argument, 0, 0}, // zaprett-android: app dns\n',
    ),
    (
        "tpws.c",
        b"\t\tcase IDX_NO_RESOLVE:\n",
        b"\t\tcase IDX_SOCKS_TG_BRIDGE: // zaprett-android: telegram bridge\n"
        b"\t\tcase IDX_SOCKS_DNS: // zaprett-android: app dns\n"
        b"\t\t\t{\n"
        b"\t\t\t\tint p = atoi(optarg);\n"
        b"\t\t\t\tif (p<1 || p>65535)\n"
        b"\t\t\t\t{\n"
        b"\t\t\t\t\tDLOG_ERR(\"bad value for socks-tg-bridge or socks-dns\\n\");\n"
        b"\t\t\t\t\texit_clean(1);\n"
        b"\t\t\t\t}\n"
        b"\t\t\t\tif (option_index==IDX_SOCKS_TG_BRIDGE) params.socks_tg_port = (uint16_t)p;\n"
        b"\t\t\t\telse params.socks_dns_port = (uint16_t)p;\n"
        b"\t\t\t}\n"
        b"\t\t\tbreak;\n"
        b"\t\tcase IDX_NO_RESOLVE:\n",
    ),
    (
        "tpws.c",
        b'\t\t" --socks-udp-relay=<port>\\t\\t; answer socks5 UDP ASSOCIATE with 127.0.0.1:<port> (zaprett-android: socks udp relay)\\n"\n',
        b'\t\t" --socks-udp-relay=<port>\\t\\t; answer socks5 UDP ASSOCIATE with 127.0.0.1:<port> (zaprett-android: socks udp relay)\\n"\n'
        b'\t\t" --socks-tg-bridge=<port>\\t\\t; send connections to Telegram addresses to 127.0.0.1:<port> (zaprett-android: telegram bridge)\\n"\n'
        b'\t\t" --socks-dns=<port>\\t\\t\\t; resolve socks5 host names through 127.0.0.1:<port> (zaprett-android: app dns)\\n"\n',
    ),
    (
        "tpws_conn.c",
        b"static bool connect_remote_conn(tproxy_conn_t *conn)\n{\n\tint mss=0;\n\n",
        b"// zaprett-android: telegram bridge\n"
        b"// Telegram apps connect to the data centers by address, without a host name. Networks are from\n"
        b"// https://core.telegram.org/resources/cidr.txt plus 95.161.76.0/24 (built into the Android app).\n"
        b"static bool is_telegram_addr(const struct sockaddr *sa)\n"
        b"{\n"
        b"\tif (sa->sa_family==AF_INET)\n"
        b"\t{\n"
        b"\t\tstatic const struct { uint32_t net; uint8_t len; } n4[] = {\n"
        b"\t\t\t{0x5B6C3800,22},{0x5B6C0400,22},{0x5B6C0800,22},{0x5B6C1000,22},{0x5B6C0C00,22},\n"
        b"\t\t\t{0x959AA000,20},{0x5B69C000,23},{0x5B6C1400,22},{0xB94C9700,24},{0x5FA14C00,24}\n"
        b"\t\t};\n"
        b"\t\tuint32_t a = ntohl(((const struct sockaddr_in*)sa)->sin_addr.s_addr);\n"
        b"\t\tfor (size_t i=0;i<sizeof(n4)/sizeof(*n4);i++)\n"
        b"\t\t\tif (!((a ^ n4[i].net) >> (32-n4[i].len))) return true;\n"
        b"\t}\n"
        b"\telse if (sa->sa_family==AF_INET6)\n"
        b"\t{\n"
        b"\t\tstatic const struct { uint8_t net[6]; uint8_t bytes; } n6[] = {\n"
        b"\t\t\t{{0x20,0x01,0x0b,0x28,0xf2,0x3d},6},{{0x20,0x01,0x0b,0x28,0xf2,0x3f},6},\n"
        b"\t\t\t{{0x20,0x01,0x06,0x7c,0x04,0xe8},6},{{0x20,0x01,0x0b,0x28,0xf2,0x3c},6},\n"
        b"\t\t\t{{0x2a,0x0a,0xf2,0x80,0,0},4}\n"
        b"\t\t};\n"
        b"\t\tconst uint8_t *a = ((const struct sockaddr_in6*)sa)->sin6_addr.s6_addr;\n"
        b"\t\tfor (size_t i=0;i<sizeof(n6)/sizeof(*n6);i++)\n"
        b"\t\t\tif (!memcmp(a,n6[i].net,n6[i].bytes)) return true;\n"
        b"\t}\n"
        b"\treturn false;\n"
        b"}\n"
        b"// The bridge learns the original destination from a fixed 23-byte header: \"ZTG1\", family (4/6), port, address.\n"
        b"static bool tg_bridge_send_header(tproxy_conn_t *conn)\n"
        b"{\n"
        b"\tuint8_t h[23];\n"
        b"\tmemset(h,0,sizeof(h));\n"
        b"\tmemcpy(h,\"ZTG1\",4);\n"
        b"\tif (conn->dest.sa_family==AF_INET)\n"
        b"\t{\n"
        b"\t\th[4] = 4;\n"
        b"\t\tmemcpy(h+5,&((struct sockaddr_in*)&conn->dest)->sin_port,2);\n"
        b"\t\tmemcpy(h+7,&((struct sockaddr_in*)&conn->dest)->sin_addr,4);\n"
        b"\t}\n"
        b"\telse\n"
        b"\t{\n"
        b"\t\th[4] = 6;\n"
        b"\t\tmemcpy(h+5,&((struct sockaddr_in6*)&conn->dest)->sin6_port,2);\n"
        b"\t\tmemcpy(h+7,&((struct sockaddr_in6*)&conn->dest)->sin6_addr,16);\n"
        b"\t}\n"
        b"\treturn send(conn->fd,h,sizeof(h),MSG_DONTWAIT|MSG_NOSIGNAL)==sizeof(h);\n"
        b"}\n\n"
        b"static bool connect_remote_conn(tproxy_conn_t *conn)\n{\n\tint mss=0;\n\n"
        b"\tif (params.socks_tg_port && conn->conn_type==CONN_TYPE_SOCKS && !conn->track.hostname && is_telegram_addr((struct sockaddr *)&conn->dest)) // zaprett-android: telegram bridge\n"
        b"\t{\n"
        b"\t\tstruct sockaddr_in sa;\n"
        b"\t\tmemset(&sa,0,sizeof(sa));\n"
        b"\t\tsa.sin_family = AF_INET;\n"
        b"\t\tsa.sin_port = htons(params.socks_tg_port);\n"
        b"\t\tsa.sin_addr.s_addr = htonl(INADDR_LOOPBACK);\n"
        b"\t\tVPRINT(\"telegram address, using the bridge\\n\");\n"
        b"\t\tconn->partner->tg_bridge = true;\n"
        b"\t\treturn (conn->partner->fd = connect_remote((struct sockaddr *)&sa, 0))>=0;\n"
        b"\t}\n\n",
    ),
    (
        "tpws_conn.c",
        b"\t\tconn->state = CONN_AVAILABLE;\n\t}\n\tproxy_remote_conn_ack(conn,get_so_error(conn->fd));\n",
        b"\t\tconn->state = CONN_AVAILABLE;\n"
        b"\t\tif (conn->tg_bridge && !tg_bridge_send_header(conn)) return false; // zaprett-android: telegram bridge\n"
        b"\t}\n\tproxy_remote_conn_ack(conn,get_so_error(conn->fd));\n",
    ),
    # ---- zaprett-android: app dns -------------------------------------------------------------
    (
        "resolver.c",
        b"static void *resolver_thread(void *arg)\n{\n",
        b"// zaprett-android: app dns\n"
        b"// Asks the app's resolver: \"<name> <port>\\n\" -> \"<numeric address>\\n\", or \"-\\n\" when the name does not exist.\n"
        b"// Returns false when the resolver did not answer; the caller then uses getaddrinfo as before.\n"
        b"static bool app_dns_resolve(const char *dom, uint16_t port, char *ip, size_t ip_size)\n"
        b"{\n"
        b"\tstruct sockaddr_in sa;\n"
        b"\tstruct timeval tv = { .tv_sec = 8 };\n"
        b"\tchar req[sizeof(((struct resolve_item*)0)->dom)+8];\n"
        b"\tsize_t got=0;\n"
        b"\tbool ok=false;\n"
        b"\tint fd = socket(AF_INET,SOCK_STREAM,0);\n"
        b"\tif (fd<0) return false;\n"
        b"\tsetsockopt(fd,SOL_SOCKET,SO_RCVTIMEO,&tv,sizeof(tv));\n"
        b"\tsetsockopt(fd,SOL_SOCKET,SO_SNDTIMEO,&tv,sizeof(tv));\n"
        b"\tmemset(&sa,0,sizeof(sa));\n"
        b"\tsa.sin_family = AF_INET;\n"
        b"\tsa.sin_port = htons(params.socks_dns_port);\n"
        b"\tsa.sin_addr.s_addr = htonl(INADDR_LOOPBACK);\n"
        b"\tint len = snprintf(req,sizeof(req),\"%s %u\\n\",dom,port);\n"
        b"\tif (len>0 && len<(int)sizeof(req) && !connect(fd,(struct sockaddr*)&sa,sizeof(sa)) && send(fd,req,len,MSG_NOSIGNAL)==len)\n"
        b"\t{\n"
        b"\t\twhile (got+1<ip_size)\n"
        b"\t\t{\n"
        b"\t\t\tssize_t r = recv(fd,ip+got,ip_size-1-got,0);\n"
        b"\t\t\tif (r<=0) break;\n"
        b"\t\t\tgot += r;\n"
        b"\t\t\tif (ip[got-1]=='\\n') { ip[got-1]=0; ok=got>1; break; }\n"
        b"\t\t}\n"
        b"\t}\n"
        b"\tclose(fd);\n"
        b"\treturn ok;\n"
        b"}\n\n"
        b"static void *resolver_thread(void *arg)\n{\n",
    ),
    (
        "resolver.c",
        b"\t\t\t\tri->ga_res = getaddrinfo(ri->dom,sport,&hints,&ai);\n",
        b"\t\t\t\tchar app_ip[64]; // zaprett-android: app dns\n"
        b"\t\t\t\tif (params.socks_dns_port && app_dns_resolve(ri->dom,ri->port,app_ip,sizeof(app_ip)))\n"
        b"\t\t\t\t{\n"
        b"\t\t\t\t\thints.ai_flags = AI_NUMERICHOST;\n"
        b"\t\t\t\t\tri->ga_res = *app_ip=='-' ? EAI_NONAME : getaddrinfo(app_ip,sport,&hints,&ai);\n"
        b"\t\t\t\t}\n"
        b"\t\t\t\telse\n"
        b"\t\t\t\tri->ga_res = getaddrinfo(ri->dom,sport,&hints,&ai);\n",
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
    return 0 if total == 24 else 1


if __name__ == "__main__":
    sys.exit(main())

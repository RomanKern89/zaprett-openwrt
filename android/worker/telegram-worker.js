// zaprett: your own free Cloudflare Worker for Telegram photos and videos.
//
// Needed only when the provider blocks the address of Telegram's CDN (DC 203) completely. The Worker passes the
// bytes on unchanged: they are encrypted between the Telegram app and Telegram. It connects to Telegram's
// networks only, so it cannot be used as a proxy to anything else.
// How to set it up: android/README.md

import { connect } from "cloudflare:sockets";

// https://core.telegram.org/resources/cidr.txt (IPv4)
const NETWORKS = ["91.108.56.0/22", "91.108.4.0/22", "91.108.8.0/22", "91.108.16.0/22", "91.108.12.0/22",
	"149.154.160.0/20", "91.105.192.0/23", "91.108.20.0/22", "185.76.151.0/24"];

function toNumber(ip) {
	const m = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(ip || "");
	if (!m) return -1;
	const p = m.slice(1).map(Number);
	return p.some((x) => x > 255) ? -1 : ((p[0] << 24) | (p[1] << 16) | (p[2] << 8) | p[3]) >>> 0;
}

export function isTelegram(ip) {
	const a = toNumber(ip);
	return a >= 0 && NETWORKS.some((n) => {
		const [net, len] = n.split("/");
		return (a ^ toNumber(net)) >>> (32 - len) === 0;
	});
}

export default {
	async fetch(request) {
		const url = new URL(request.url);
		if (url.pathname !== "/apiws") return new Response("zaprett worker is running\n");
		const dst = url.searchParams.get("dst");
		if (!isTelegram(dst)) return new Response("not a Telegram address\n", { status: 403 });
		if ((request.headers.get("Upgrade") || "").toLowerCase() !== "websocket") {
			return new Response("WebSocket expected\n", { status: 426 });
		}

		const [client, server] = Object.values(new WebSocketPair());
		server.accept();
		server.binaryType = "arraybuffer";
		const socket = connect({ hostname: dst, port: 443 });
		const writer = socket.writable.getWriter();
		const close = () => {
			try { server.close(1000); } catch {}
			socket.close().catch(() => {});
		};

		// Writes go one after another, so the order of packets is kept.
		let queue = Promise.resolve();
		server.addEventListener("message", (e) => {
			queue = queue.then(() => writer.write(new Uint8Array(e.data))).catch(close);
		});
		server.addEventListener("close", close);
		server.addEventListener("error", close);

		(async () => {
			const reader = socket.readable.getReader();
			for (;;) {
				const { value, done } = await reader.read();
				if (done) break;
				server.send(value);
			}
		})().catch(() => {}).finally(close);

		const protocol = request.headers.get("Sec-WebSocket-Protocol");
		return new Response(null, { status: 101, webSocket: client, headers: protocol ? { "Sec-WebSocket-Protocol": protocol.split(",")[0].trim() } : {} });
	},
};

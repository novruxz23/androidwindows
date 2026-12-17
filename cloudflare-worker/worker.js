// Cloudflare Worker: uygulamaya taze TURN şifreleri verir.
// Ayarlar → Variables and Secrets bölümünde şunları ekle:
//   TURN_KEY_ID     (Text)   : Cloudflare TURN Key ID
//   TURN_API_TOKEN  (Secret) : Cloudflare TURN API Token
export default {
  async fetch(request, env) {
    // Eşleşme ve bağlantı kurma (sinyal) istekleri
    if (request.headers.get('Upgrade') === 'websocket') {
      return env.SIGNAL.get(env.SIGNAL.idFromName('a3a')).fetch(request);
    }

    if (new URL(request.url).pathname === '/inbox') {
      return env.SIGNAL.get(env.SIGNAL.idFromName('a3a')).fetch(request);
    }

    const cors = {
      'Access-Control-Allow-Origin': '*',
      'Access-Control-Allow-Methods': 'GET, OPTIONS',
      'Cache-Control': 'no-store',
    };
    if (request.method === 'OPTIONS') return new Response(null, { headers: cors });

    const r = await fetch(
      'https://rtc.live.cloudflare.com/v1/turn/keys/' + env.TURN_KEY_ID + '/credentials/generate-ice-servers',
      {
        method: 'POST',
        headers: {
          Authorization: 'Bearer ' + env.TURN_API_TOKEN,
          'Content-Type': 'application/json',
        },
        body: JSON.stringify({ ttl: 86400 }),
      }
    );
    return new Response(await r.text(), {
      status: r.status,
      headers: { ...cors, 'Content-Type': 'application/json' },
    });
  },
};

// İki telefonu birbirine bulduran küçük sunucu (0.peerjs.com yerine)
export class Signal {
  constructor(ctx) {
    this.ctx = ctx;
    // kalp atışları sunucuyu uyandırmasın
    ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair('{"type":"HEARTBEAT"}', '{"type":"HEARTBEAT"}'));
  }

  async fetch(request) {
    const url = new URL(request.url);
    const room = url.searchParams.get('room');
    // Uygulama kapalıyken Android servisi yeni mesajları buradan sorar
    if (url.pathname === '/inbox') {
      const me = url.searchParams.get('me') || '';
      const since = +url.searchParams.get('since') || 0;
      if (!/^[a-z0-9]{8,40}$/.test(room || '') || !/^g_[a-z0-9]{1,20}$/.test(me)) return new Response('yok', { status: 400 });
      const tag = 'box:' + room;
      const all = await this.ctx.storage.list({ prefix: tag + '|messages/' });
      const msgs = [...all.values()]
        .filter((d) => d && d.uid !== me && +d.ts > since)
        .sort((a, b) => a.ts - b.ts)
        .map((d) => ({ ts: +d.ts, text: d.call ? '' : String(d.text || 'Yeni mesaj').slice(0, 200) }));
      if (msgs.length) {
        // telefona ulaştı: çift gri tik
        const p = 'receipts/' + me;
        const o = (await this.ctx.storage.get(tag + '|' + p)) || {};
        const d = { dlv: Math.max(+o.dlv || 0, msgs.at(-1).ts), read: +o.read || 0 };
        await this.ctx.storage.put(tag + '|' + p, d);
        for (const t of this.ctx.getWebSockets(tag)) if (t.readyState === 1) t.send(JSON.stringify({ type: 'DOC', p, d }));
      }
      return Response.json(msgs.slice(-6));
    }
    if (url.pathname === '/box') {
      if (!room || !/^[a-z0-9]{8,40}$/.test(room)) return new Response('oda yok', { status: 400 });
      const [c, s] = Object.values(new WebSocketPair());
      this.ctx.acceptWebSocket(s, ['box:' + room]);
      return new Response(null, { status: 101, webSocket: c });
    }
    const id = url.searchParams.get('id');
    if (!id || id.length > 80) return new Response('id yok', { status: 400 });
    // aynı telefon yeniden bağlanırsa eski bağlantıyı kapat
    for (const old of this.ctx.getWebSockets(id)) old.close(1000, 'yenilendi');
    const [client, server] = Object.values(new WebSocketPair());
    this.ctx.acceptWebSocket(server, [id]);
    return new Response(null, { status: 101, webSocket: client });
  }

  // Posta kutusu: mesajları saklar ve karşı tarafa iletir
  async box(ws, tag, m) {
    const prefix = tag + '|';
    if (m.type === 'SYNC') {
      const all = await this.ctx.storage.list({ prefix });
      for (const [k, d] of all) ws.send(JSON.stringify({ type: 'DOC', p: k.slice(prefix.length), d }));
      ws.send('{"type":"END"}');
      return;
    }
    if (m.type !== 'PUT' || !/^(messages|receipts)\/[\w-]{1,80}$/.test(m.p)) return;
    const key = prefix + m.p;
    let d = m.d;
    if (d && m.p.startsWith('receipts/')) {
      const o = (await this.ctx.storage.get(key)) || {};
      d = { dlv: Math.max(+d.dlv || 0, +o.dlv || 0), read: Math.max(+d.read || 0, +o.read || 0) };
    }
    await this.ctx.storage.put(key, d); // silinen mesaj null olarak kalır, karşı taraf da silsin
    ws.send(JSON.stringify({ type: 'OK', p: m.p }));
    for (const t of this.ctx.getWebSockets(tag)) {
      if (t !== ws && t.readyState === 1) t.send(JSON.stringify({ type: 'DOC', p: m.p, d }));
    }
  }

  webSocketMessage(ws, raw) {
    let m;
    try { m = JSON.parse(raw); } catch (e) { return; }
    const tag = this.ctx.getTags(ws)[0];
    if (tag.startsWith('box:')) return this.box(ws, tag, m);
    if (!['OFFER', 'ANSWER', 'CANDIDATE'].includes(m.type)) return;
    const src = this.ctx.getTags(ws)[0];
    const targets = this.ctx.getWebSockets(String(m.dst)).filter((t) => t.readyState === 1);
    if (!targets.length) {
      if (m.type === 'OFFER') ws.send(JSON.stringify({ type: 'EXPIRE', src: m.dst }));
      return;
    }
    targets.at(-1).send(JSON.stringify({ ...m, src }));
  }

  webSocketClose(ws) {
    try { ws.close(); } catch (e) {}
  }
}

// Cloudflare Worker: uygulamaya taze TURN şifreleri verir.
// Ayarlar → Variables and Secrets bölümünde şunları ekle:
//   TURN_KEY_ID     (Text)   : Cloudflare TURN Key ID
//   TURN_API_TOKEN  (Secret) : Cloudflare TURN API Token
export default {
  async fetch(request, env) {
    if (['/peerjs', '/durum', '/oda', '/yeni'].includes(new URL(request.url).pathname)) {
      return env.HUB.get(env.HUB.idFromName('main')).fetch(request);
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
 
export class Signal { constructor() {} }

// Eşleştirme sunucusu: iki telefonun mesajlarını birbirine iletir.
export class Hub {
  constructor(ctx) { this.ctx = ctx; }

  find(id) {
    return this.ctx.getWebSockets(id).filter((w) => w.readyState === 1).pop();
  }

  /* mesaj odası: iki telefonun mesajlarını saklamadan birbirine aktarır */
  others(oda, id) {
    return this.ctx.getWebSockets('oda:' + oda).filter((w) => w.readyState === 1 && w.deserializeAttachment().id !== id);
  }

  async join(request, oda, id) {
    if (request.headers.get('Upgrade') !== 'websocket' || !oda || !id || oda.length > 64 || id.length > 64) {
      return new Response('websocket gerekli', { status: 400 });
    }
    const [client, server] = Object.values(new WebSocketPair());
    for (const w of this.ctx.getWebSockets('oda:' + oda)) {
      if (w.deserializeAttachment().id === id) try { w.close(1000); } catch (e) {}
    }
    this.ctx.acceptWebSocket(server, ['oda:' + oda]);
    server.serializeAttachment({ oda, id });
    const list = this.others(oda, id);
    for (const w of list) w.send('#peer');
    if (list.length) server.send('#peer');
    /* karşı tarafın, sen yokken bıraktığı mesajlar */
    for (const v of (await this.ctx.storage.list({ prefix: oda + '|' })).values()) if (v.from !== id) server.send(v.text);
    return new Response(null, { status: 101, webSocket: client });
  }

  async fetch(request) {
    const url = new URL(request.url);
    if (url.pathname === '/durum') {
      const n = this.ctx.getWebSockets()
        .filter((w) => w.readyState === 1 && w.deserializeAttachment().oda === 'nvrxkalpada').length;
      return new Response('bagli telefon: ' + n, { headers: { 'Cache-Control': 'no-store' } });
    }
    const id = url.searchParams.get('id');
    if (url.pathname === '/yeni') {
      const v = await this.ctx.storage.get('son|' + url.searchParams.get('oda'));
      return new Response(JSON.stringify(v && v.from !== id ? { n: v.n, text: v.text } : { n: 0 }), { headers: { 'Cache-Control': 'no-store' } });
    }
    if (url.pathname === '/oda') return this.join(request, url.searchParams.get('oda'), id);
    const token = url.searchParams.get('token');
    if (request.headers.get('Upgrade') !== 'websocket' || !id || !token || id.length > 64) {
      return new Response('websocket gerekli', { status: 400 });
    }
    const [client, server] = Object.values(new WebSocketPair());
    const old = this.find(id);
    if (old && old.deserializeAttachment().token !== token) {
      server.accept();
      server.send(JSON.stringify({ type: 'ID-TAKEN' }));
      server.close(1000);
    } else {
      if (old) old.close(1000);
      this.ctx.acceptWebSocket(server, [id]);
      server.serializeAttachment({ id, token });
      server.send(JSON.stringify({ type: 'OPEN' }));
    }
    return new Response(null, { status: 101, webSocket: client });
  }

  async webSocketMessage(ws, text) {
    const a = ws.deserializeAttachment();
    if (a.oda) {
      if (text === '#hb') return ws.send('#ok');
      for (const w of this.others(a.oda, a.id)) w.send(text);
      if (typeof text === 'string' && text.startsWith('{"t":"w",')) {
        const m = JSON.parse(text), p = String(m.p);
        if (p.startsWith('messages/') && m.d && !(await this.ctx.storage.get(a.oda + '|' + p))) {
          const d = m.d, type = String((d.file && d.file.type) || '');
          const t = d.text ? String(d.text) : d.sticker ? 'Çıkartma' : d.img ? '📷 Fotoğraf' : d.call ? '📞 Arama'
            : type.startsWith('audio') ? '🎤 Sesli mesaj' : type.startsWith('video') ? '🎥 Video' : d.file ? '📎 Dosya' : 'Yeni mesaj';
          await this.ctx.storage.put('son|' + a.oda, { from: a.id, n: Date.now(), text: t.slice(0, 200) });
        }
        await this.ctx.storage.put(a.oda + '|' + p, { from: a.id, text });
        ws.send('#ack ' + p);
      }
      return;
    }
    let m;
    try { m = JSON.parse(text); } catch (e) { return; }
    if (!['OFFER', 'ANSWER', 'CANDIDATE'].includes(m.type) || typeof m.dst !== 'string') return;
    const to = this.find(m.dst);
    if (to) to.send(JSON.stringify({ type: m.type, src: ws.deserializeAttachment().id, payload: m.payload }));
    else if (m.type === 'OFFER') ws.send(JSON.stringify({ type: 'EXPIRE', src: m.dst }));
  }

  webSocketClose(ws) {
    const a = ws.deserializeAttachment();
    if (a && a.oda && !this.ctx.getWebSockets('oda:' + a.oda).some((w) => w !== ws && w.readyState === 1 && w.deserializeAttachment().id === a.id)) {
      for (const w of this.others(a.oda, a.id)) w.send('#gone');
    }
    try { ws.close(1000); } catch (e) {}
  }
}

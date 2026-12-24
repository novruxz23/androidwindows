// Cloudflare Worker: uygulamaya taze TURN şifreleri verir.
// Ayarlar → Variables and Secrets bölümünde şunları ekle:
//   TURN_KEY_ID     (Text)   : Cloudflare TURN Key ID
//   TURN_API_TOKEN  (Secret) : Cloudflare TURN API Token
export default {
  async fetch(request, env) {
    if (['/peerjs', '/durum', '/oda', '/yeni', '/kayit', '/bilgi', '/karsi', '/ara', '/sifirla'].includes(new URL(request.url).pathname)) {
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
  constructor(ctx, env) { this.ctx = ctx; this.env = env; }

  /* Her odada en çok iki telefon kayıt olabilir; her biri kendi gizli anahtarıyla tanınır. */
  async uye(b) {
    if (!b.oda || !b.id || !b.k) return null;
    const list = (await this.ctx.storage.get('uye|' + b.oda)) || [];
    let u = list.find((x) => x.k === b.k);
    if (!u) {
      if (list.length >= 2) return null;
      u = { k: b.k };
      list.push(u);
    }
    u.id = b.id;
    if (b.token) u.token = b.token;
    await this.ctx.storage.put('uye|' + b.oda, list);
    return { ben: u, o: list.find((x) => x !== u) };
  }

  /* Firebase'e "karşı telefonu uyandır" der. FB_SERVICE_ACCOUNT gizli değişkeni gerekir. */
  async push(oda, from, data, ttl) {
    try {
      const u = ((await this.ctx.storage.get('uye|' + oda)) || []).find((x) => x.id !== from && x.token);
      if (!u || !this.env.FB_SERVICE_ACCOUNT) return;
      const sa = JSON.parse(this.env.FB_SERVICE_ACCOUNT);
      const r = await fetch('https://fcm.googleapis.com/v1/projects/' + sa.project_id + '/messages:send', {
        method: 'POST',
        headers: { Authorization: 'Bearer ' + (await this.erisim(sa)), 'Content-Type': 'application/json' },
        body: JSON.stringify({ message: { token: u.token, data, android: { priority: 'HIGH', ttl } } }),
      });
      if (!r.ok) console.log('fcm', r.status, await r.text());
    } catch (e) { console.log('fcm', String(e)); }
  }

  async erisim(sa) {
    const now = Math.floor(Date.now() / 1000);
    if (this.jeton && this.jetonBitis > now + 60) return this.jeton;
    const b64 = (v) => btoa(typeof v === 'string' ? v : String.fromCharCode(...new Uint8Array(v))).replace(/=+$/, '').replace(/\+/g, '-').replace(/\//g, '_');
    const govde = b64(JSON.stringify({ alg: 'RS256', typ: 'JWT' })) + '.' + b64(JSON.stringify({
      iss: sa.client_email, scope: 'https://www.googleapis.com/auth/firebase.messaging',
      aud: 'https://oauth2.googleapis.com/token', iat: now, exp: now + 3600 }));
    const der = Uint8Array.from(atob(sa.private_key.replace(/-----[^-]+-----|\s/g, '')), (c) => c.charCodeAt(0));
    const key = await crypto.subtle.importKey('pkcs8', der, { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' }, false, ['sign']);
    const imza = await crypto.subtle.sign('RSASSA-PKCS1-v1_5', key, new TextEncoder().encode(govde));
    const r = await fetch('https://oauth2.googleapis.com/token', {
      method: 'POST',
      body: new URLSearchParams({ grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer', assertion: govde + '.' + b64(imza) }),
    });
    const j = await r.json();
    if (!j.access_token) throw new Error('jeton alinamadi');
    this.jeton = j.access_token;
    this.jetonBitis = now + j.expires_in;
    return this.jeton;
  }

  async telefon(path, b) {
    const u = await this.uye(b);
    if (!u) return new Response('yetkisiz', { status: 403 });
    let out = {};
    if (path === '/bilgi') {
      const k = 'bilgi|' + b.oda + '|' + b.id;
      if (b.tel && Object.keys(b.tel).length) await this.ctx.storage.put(k, { n: Date.now(), tel: b.tel });
      else await this.ctx.storage.delete(k);
    } else if (path === '/karsi' && u.o) {
      const v = await this.ctx.storage.get('bilgi|' + b.oda + '|' + u.o.id);
      if (v) out = { ...v.tel, n: v.n, yas: Date.now() - v.n };
    } else if (path === '/ara') {
      if (b.iptal) {
        await this.ctx.storage.delete('ara|' + b.oda);
        await this.push(b.oda, b.id, { tur: 'iptal' }, '30s');
      } else {
        const n = Date.now();
        await this.ctx.storage.put('ara|' + b.oda, { from: b.id, n });
        await this.push(b.oda, b.id, { tur: 'ara', n: String(n) }, '30s');
      }
    }
    return new Response(JSON.stringify(out), { headers: { 'Cache-Control': 'no-store' } });
  }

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
    if (['/kayit', '/bilgi', '/karsi', '/ara'].includes(url.pathname)) {
      if (request.method !== 'POST') return new Response('post gerekli', { status: 405 });
      let b;
      try { b = await request.json(); } catch (e) { return new Response('hata', { status: 400 }); }
      return this.telefon(url.pathname, b);
    }
    /* uygulamayı silip yeniden kurunca kayıtları sıfırlamak için */
    if (url.pathname === '/sifirla') {
      if (!this.env.SIFIRLA || url.searchParams.get('k') !== this.env.SIFIRLA) return new Response('yetkisiz', { status: 403 });
      for (const p of ['uye|', 'bilgi|']) for (const k of (await this.ctx.storage.list({ prefix: p })).keys()) await this.ctx.storage.delete(k);
      return new Response('sifirlandi');
    }
    const id = url.searchParams.get('id');
    if (url.pathname === '/yeni') {
      const v = await this.ctx.storage.get('son|' + url.searchParams.get('oda'));
      const out = v && v.from !== id ? { n: v.n, text: v.text } : { n: 0 };
      const a = await this.ctx.storage.get('ara|' + url.searchParams.get('oda'));
      if (a && a.from !== id && Date.now() - a.n < 35000) out.ara = a.n;
      return new Response(JSON.stringify(out), { headers: { 'Cache-Control': 'no-store' } });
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
          const n = Date.now();
          await this.ctx.storage.put('son|' + a.oda, { from: a.id, n, text: t.slice(0, 200) });
          this.ctx.waitUntil(this.push(a.oda, a.id, { tur: 'msg', n: String(n), text: t.slice(0, 200) }, '86400s'));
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

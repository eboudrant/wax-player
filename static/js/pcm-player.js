// ─────────────────────────────────────────────────────────────────
//  AIFF IN BROWSERS THAT DO NOT PLAY IT (Chrome, Firefox, Edge)
//  The server sends the file as it is; this player reads the AIFF samples itself (AIFF is plain PCM) and plays them
//  with the Web Audio API. It streams: Range requests from where playback starts, about a second of sound scheduled
//  at a time, at most a few seconds ahead. It looks like an <audio> element to browser-player.js: src, load(),
//  play(), pause(), currentTime, duration, paused, ended, readyState, volume, error and the same events.
// ─────────────────────────────────────────────────────────────────

class PcmPlayer extends EventTarget {
  static ctx = null;
  static context() {
    if (!PcmPlayer.ctx) PcmPlayer.ctx = new (window.AudioContext || window.webkitAudioContext)();
    return PcmPlayer.ctx;
  }
  /** A click lets the audio context start (browsers keep it suspended until then). */
  static unlock() {
    if (PcmPlayer.ctx && PcmPlayer.ctx.state === 'suspended') PcmPlayer.ctx.resume().catch(() => {});
  }

  constructor() {
    super();
    this._src = '';
    this.paused = true;
    this.ended = false;
    this.readyState = 0;
    this.error = null;
    this.preload = 'auto';
    this.muted = false;
    this._volume = 1;
    this._fmt = null;  // {channels, frames, bits, rate, dataStart, littleEndian, float}
    this._pos = 0;  // seconds, while paused
    this._gen = 0;  // bumped on every start or stop: callbacks of an older run do nothing
    this._gain = null;
    this._sources = [];
    this._abort = null;
    this._header = null;
    this._ask = null;  // the play() that counts: a pause, another file or a later play() takes its place
  }

  get src() { return this._src; }
  set src(v) { this._src = v || ''; this.load(); }
  removeAttribute(name) { if (name === 'src') this._src = ''; }

  get duration() { return this._fmt ? this._fmt.frames / this._fmt.rate : NaN; }
  get volume() { return this._volume; }
  set volume(v) {
    this._volume = v;
    if (this._gain) this._gain.gain.value = v;
  }

  get currentTime() {
    if (this.paused || this._t0 === undefined) return this._pos;
    const t = this._startPos + Math.max(0, PcmPlayer.ctx.currentTime - this._t0);
    return Math.min(t, this._until, this.duration || t);
  }

  /** As an <audio>'s: 4 while there is sound, less while it is waited for. */
  get readyState() { return this._ready === 4 && !this.paused && this._waits() ? 2 : this._ready; }
  set readyState(n) { this._ready = n; }

  /** All that came has been heard, and there is more to come: the line is slow, or stands still. */
  _waits() { return this._t0 !== undefined && this.currentTime >= this._until && this._until < this.duration; }
  set currentTime(t) {
    t = Math.max(0, Math.min(Number(t) || 0, (this.duration || 0)));
    if (this.paused) { this._pos = t; this.ended = false; return; }
    this._start(t);
  }

  load() {
    this._stop();
    this._ask = null;
    this.paused = true;
    this.ended = false;
    this.readyState = 0;
    this.error = null;
    this._fmt = null;
    this._pos = 0;
    this._header = this._src ? this._readHeader(this._src) : null;
  }

  async play() {
    if (!this._src) throw new DOMException('no source', 'NotSupportedError');
    const mine = this._ask = {};
    const ctx = PcmPlayer.context();
    if (ctx.state !== 'running') {
      await Promise.race([ctx.resume(), new Promise(r => setTimeout(r, 400))]);
      if (ctx.state !== 'running') throw new DOMException('a click is needed to play', 'NotAllowedError');
    }
    await this._header;
    if (this._ask !== mine) return;  // paused, or another file, while the header came
    if (this.error) throw new DOMException(this.error.message, 'NotSupportedError');
    if (!this.paused) return;
    if (this.ended) { this._pos = 0; this.ended = false; }
    this.paused = false;
    this.dispatchEvent(new Event('play'));
    this._start(this._pos);
  }

  pause() {
    this._ask = null;
    if (this.paused) return;
    this._pos = this.currentTime;
    this._stop();
    this.paused = true;
    this.dispatchEvent(new Event('pause'));
  }

  // ── header: COMM (format) and SSND (where the samples start) ──

  async _readHeader(url) {
    try {
      const r = await fetch(url, { headers: { Range: 'bytes=0-131071' } });
      const bytes = r.ok ? await r.arrayBuffer() : null;
      if (url !== this._src) return;  // another file meanwhile: a fault of this one is not its
      if (!bytes) throw this._fail(2, `HTTP ${r.status}`);
      const v = new DataView(bytes);
      const tag = o => String.fromCharCode(v.getUint8(o), v.getUint8(o + 1), v.getUint8(o + 2), v.getUint8(o + 3));
      if (v.byteLength < 12 || tag(0) !== 'FORM' || !['AIFF', 'AIFC'].includes(tag(8))) throw this._fail(4, 'not an AIFF file');
      let fmt = null;
      let o = 12;
      while (o + 8 <= v.byteLength) {
        const id = tag(o);
        const size = v.getUint32(o + 4);
        if (id === 'COMM') {
          const comp = tag(8) === 'AIFC' ? tag(o + 26) : 'NONE';
          const kinds = { NONE: [false, false], twos: [false, false], sowt: [true, false], fl32: [false, true], FL32: [false, true] };
          if (!kinds[comp]) throw this._fail(4, `AIFF compression ${comp} is not supported`);
          fmt = {
            channels: v.getUint16(o + 8), frames: v.getUint32(o + 10), bits: v.getUint16(o + 14),
            rate: PcmPlayer._extended(v, o + 16), littleEndian: kinds[comp][0], float: kinds[comp][1],
          };
        } else if (id === 'SSND') {
          if (!fmt) throw this._fail(4, 'AIFF without a format chunk');
          fmt.dataStart = o + 16 + v.getUint32(o + 8);
          break;
        }
        o += 8 + size + (size % 2);  // chunks are padded to an even size
      }
      if (!fmt || fmt.dataStart === undefined || !fmt.channels || !fmt.rate) throw this._fail(4, 'AIFF header not understood');
      fmt.bytes = fmt.float ? 4 : Math.ceil(fmt.bits / 8);
      fmt.block = fmt.bytes * fmt.channels;
      if (url !== this._src) return;
      this._fmt = fmt;
      this.readyState = 1;
      this.dispatchEvent(new Event('loadedmetadata'));
    } catch (e) {
      if (url !== this._src) return;
      if (!this.error) this._fail(2, e.message);
      this.dispatchEvent(new Event('error'));
    }
  }

  _fail(code, message) {
    this.error = { code, message };
    return new Error(message);
  }

  /** 80-bit IEEE extended float (the AIFF sample rate). */
  static _extended(v, o) {
    const exp = (v.getUint16(o) & 0x7fff) - 16383;
    const mant = v.getUint32(o + 2) * 2 ** 32 + v.getUint32(o + 6);
    return Math.round(mant * 2 ** (exp - 63));
  }

  // ── streaming ──

  _stop() {
    this._gen++;
    if (this._abort) this._abort.abort();
    this._abort = null;
    for (const s of this._sources) { try { s.stop(); } catch (e) { /* not started */ } }
    this._sources = [];
    this._t0 = undefined;
  }

  async _start(at) {
    this._stop();
    const gen = this._gen;
    const ctx = PcmPlayer.context();
    const f = this._fmt;
    if (!this._gain) {
      this._gain = ctx.createGain();
      this._gain.gain.value = this._volume;
      this._gain.connect(ctx.destination);
    }
    const startFrame = Math.min(f.frames, Math.floor(at * f.rate));
    this._startPos = startFrame / f.rate;
    this._pos = this._startPos;
    this.readyState = 1;  // until its first sound is here
    const abort = new AbortController();
    this._abort = abort;
    let scheduled = 0;  // frames scheduled since startFrame
    const total = f.frames - startFrame;
    if (!total) return this._finish();  // at the very end: there is nothing to ask the server for
    let all = false;  // everything there is has been scheduled: a file can hold less than its header says
    let t0 = null;
    let pending = new Uint8Array(0);
    const chunkFrames = f.rate;  // about a second per buffer
    const schedule = bytes => {
      const n = Math.floor(bytes.length / f.block);
      if (!n) return;
      const buf = ctx.createBuffer(f.channels, n, f.rate);
      const chans = Array.from({ length: f.channels }, (_, c) => buf.getChannelData(c));
      PcmPlayer._decode(bytes, n, f, chans);
      const src = ctx.createBufferSource();
      src.buffer = buf;
      src.connect(this._gain);
      if (t0 === null) {
        t0 = ctx.currentTime + 0.08;
        this._t0 = t0;
        this.readyState = 4;
        this.dispatchEvent(new Event('playing'));
      } else if (t0 + scheduled / f.rate < ctx.currentTime) {  // it comes late: a time that is over would make all the late sound start at once
        t0 = ctx.currentTime + 0.08 - scheduled / f.rate;
        this._t0 = t0;
      }
      src.start(t0 + scheduled / f.rate);
      scheduled += n;
      this._until = this._startPos + scheduled / f.rate;
      this._sources.push(src);
      src.onended = () => {
        this._sources = this._sources.filter(s => s !== src);
        if (gen === this._gen && all && !this._sources.length) this._finish();
      };
    };
    try {
      const end = f.dataStart + f.frames * f.block - 1;
      const r = await fetch(this._src, { headers: { Range: `bytes=${f.dataStart + startFrame * f.block}-${end}` }, signal: abort.signal });
      if (!r.ok || !r.body) throw new Error(`HTTP ${r.status}`);
      const reader = r.body.getReader();
      while (gen === this._gen && scheduled < total) {
        // stay at most 8 s ahead of what is heard
        while (gen === this._gen && t0 !== null && t0 + scheduled / f.rate - ctx.currentTime > 8) await new Promise(res => setTimeout(res, 500));
        const { done, value } = await reader.read();
        if (gen !== this._gen) break;
        if (value) {
          const joined = new Uint8Array(pending.length + value.length);
          joined.set(pending);
          joined.set(value, pending.length);
          pending = joined;
        }
        const want = chunkFrames * f.block;
        while (pending.length >= want || (done && pending.length >= f.block)) {
          const take = done ? Math.min(pending.length, want) - (Math.min(pending.length, want) % f.block) : want;
          if (!take) break;
          schedule(pending.subarray(0, Math.min(take, (total - scheduled) * f.block)));
          pending = pending.slice(take);
          if (scheduled >= total) break;
        }
        if (done) break;
      }
      reader.cancel().catch(() => {});
      all = true;
      if (gen === this._gen && !this._sources.length) this._finish();
    } catch (e) {
      if (gen !== this._gen || e.name === 'AbortError') return;
      this._fail(2, e.message);
      this.dispatchEvent(new Event('error'));
    }
  }

  _finish() {
    this._stop();
    this._pos = this.duration || 0;
    this.paused = true;
    this.ended = true;
    this.dispatchEvent(new Event('pause'));
    this.dispatchEvent(new Event('ended'));
  }

  /** Interleaved big- (or little-) endian integer or float samples -> one Float32Array per channel. */
  static _decode(bytes, n, f, chans) {
    const v = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    const le = f.littleEndian;
    const ch = f.channels;
    let o = 0;
    for (let i = 0; i < n; i++) {
      for (let c = 0; c < ch; c++) {
        let s;
        if (f.float) s = v.getFloat32(o, le);
        else if (f.bytes === 2) s = v.getInt16(o, le) / 32768;
        else if (f.bytes === 3) {
          const b0 = v.getUint8(o), b1 = v.getUint8(o + 1), b2 = v.getUint8(o + 2);
          const x = le ? (b2 << 16) | (b1 << 8) | b0 : (b0 << 16) | (b1 << 8) | b2;
          s = (x & 0x800000 ? x - 0x1000000 : x) / 8388608;
        } else if (f.bytes === 4) s = v.getInt32(o, le) / 2147483648;
        else s = v.getInt8(o) / 128;
        chans[c][i] = s;
        o += f.bytes;
      }
    }
  }
}

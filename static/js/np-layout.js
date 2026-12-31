// The Now Playing screen's sizes: nowplaying.js measures the text and the controls, this decides.
// One spacing everywhere (the screen's edges, between the blocks, between the two columns), the cover or the big meters
// as large as the room allows, and on two columns the title level with the top of the cover and the volume row's middle
// level with the waveform's. The text beside the cover is one line each (the whole of it on the details side, a tap on the
// cover), so the right column keeps its height whatever plays; how the room goes to the cover and the meters is decided here.
// Pure (no page): tests/np-layout.test.js.
const NpLayout = (() => {
  const METER = 1.55; // one meter's width over its height
  const PAIR = 2 * METER; // the two meters side by side, L and R: their width over their height (less the gap between them)
  const MIN_METERS = 56; // small meters lower than this: none
  const MIN_BIG = 60; // big meters lower than this: a smaller spacing
  const MIN_PANEL = 360; // the controls column beside the cover or the big meters, at least
  const MIN_COLUMN = 300; // one column: the text and the controls at least this wide, even under a smaller cover
  const MAX_TEXT = 640; // under the big meters: the text and the controls at most this wide
  const BIG_PANEL = 0.36; // beside the big meters: this share of the width for the rest
  const MIN_COVER = 0.4; // a cover smaller than this share of the screen's short side: a smaller spacing
  const PHONE = 520; // a screen on its side no higher than this is a phone's
  const SCALES = [1, 0.75, 0.5]; // the spacing tried, until everything fits

  const clamp = (lo, v, hi) => Math.max(lo, Math.min(hi, v));

  /** The spacing on a screen W x H: one column (tall) or two (wide); smaller (scale) when the screen is full. */
  function gap(W, H, wide, scale = 1) {
    const g = H <= PHONE ? 10 : wide ? clamp(16, Math.min(0.05 * W, 0.072 * H), 80) : clamp(14, Math.min(0.08 * W, 0.034 * H), 48);
    return Math.max(8, Math.round(g * scale));
  }

  /** One column: cover, waveform, text, (small meters,) buttons, volume, top to bottom. m: the measures (see solve). */
  function coverOne(W, H, m, g) {
    const roomW = W - 2 * g;
    const roomH = H - m.top - 2 * g;
    let panel = roomW;
    let art = 0;
    let fixed = 0;
    for (let i = 0; i < 3; i++) {
      fixed = m.scrub + m.infoAt(panel) + m.transport + m.actions + 4 * g;
      art = Math.floor(clamp(0, roomH - fixed, roomW));
      panel = Math.max(art, Math.min(roomW, MIN_COLUMN)); // the text as wide as the cover: one column, one edge
    }
    // small meters only in the room the cover cannot use (a tall screen): never at the cover's expense
    const spare = roomH - fixed - art - g - m.note;
    let meters = spare >= MIN_METERS ? Math.floor(Math.min(spare, (panel - m.mg) / PAIR)) : 0;
    if (meters < MIN_METERS || m.none) meters = 0;
    return { wide: false, gap: g, art, panel, meters, size: art, ok: fixed + art <= roomH + 1 && art >= MIN_COVER * Math.min(W, H - m.top) };
  }

  /**
   * Two columns: the cover and its waveform on the left; the text, (small meters,) buttons and volume on the right, as
   * tall: the small meters take what the text and the controls leave.
   */
  function coverTwo(W, H, m, g) {
    const roomW = W - 2 * g;
    const roomH = H - m.top - 2 * g;
    const pad = Math.max(0, m.scrub - m.wave / 2 - m.actions / 2); // under the volume row: its middle level with the waveform's
    const artMax = Math.floor(Math.min(roomH - g - m.scrub, roomW - g - MIN_PANEL));
    const rest = art => m.infoAt(roomW - g - art) + m.transport + m.actions + 2 * g + pad; // the right column but the meters
    // with small meters: as wide as the column (art + scrub - F - note = (roomW - g - art - mg) / PAIR), or as tall as the room leaves
    let art = artMax;
    for (let i = 0; i < 4; i++) {
      const fit = (rest(art) + m.note - m.scrub + (roomW - g - m.mg) / PAIR) / (1 + 1 / PAIR);
      const next = Math.floor(Math.min(fit, artMax));
      if (next === art) break;
      art = next;
    }
    let F = rest(art);
    let meters = Math.floor(Math.min(art + m.scrub - F - m.note, (roomW - g - art - m.mg) / PAIR));
    let split = false;
    if (meters < MIN_METERS || m.none) {
      // no meters: the right column is shorter than the cover and its waveform. By a gap or less, a smaller cover keeps
      // every gap equal; by more, the cover stays as large as it can be and the rest goes between the text and the buttons.
      meters = 0;
      art = artMax;
      for (let i = 0; i < 3; i++) {
        const art0 = Math.floor(rest(art) - g - m.scrub);
        art = artMax - art0 <= g ? Math.min(art0, artMax) : artMax;
      }
      F = rest(art);
      split = art + g + m.scrub - F > 1;
    }
    const panelH = art + g + m.scrub;
    const aligned = F + (meters ? g + meters + m.note : 0) <= panelH + 1;
    const ok = aligned && art >= MIN_COVER * Math.min(W, H - m.top);
    return { wide: true, gap: g, art, panel: roomW - g - art, meters, size: art, aligned, split, panelH, pad, ok };
  }

  /** A phone on its side: two halves, the cover in one and all the rest in the other, in the order of a phone held upright. */
  function coverHalves(W, H, m, g) {
    const half = Math.floor((W - 3 * g) / 2);
    const roomH = H - m.top - 2 * g;
    const art = Math.min(Math.floor(roomH), half);
    const ok = m.scrub + m.infoAt(half) + m.transport + m.actions <= art && art >= 120; // what is left goes between them
    return { wide: true, halves: true, gap: g, art, panel: half, meters: 0, size: art, ok };
  }

  /** The big meters across the top, the text and the controls under them (with the waveform above the volume). */
  function bigAcross(W, H, m, g) {
    const roomW = W - 2 * g;
    const roomH = H - m.top - 2 * g;
    let panel = Math.min(roomW, MAX_TEXT);
    let width = roomW;
    let height = 0;
    for (let i = 0; i < 3; i++) {
      const below = m.infoAt(panel) + m.transport + m.scrub + m.actions + 3 * g;
      height = Math.max(0, Math.min((roomW - m.mg) / PAIR, roomH - below - g - m.note));
      width = Math.floor(height * PAIR + m.mg);
      panel = clamp(Math.min(roomW, MIN_COLUMN), width, Math.min(roomW, MAX_TEXT)); // the text as wide as the meters, up to a point
    }
    return { wide: false, across: true, gap: g, big: width, panel, size: height, ok: height >= MIN_BIG };
  }

  /** The big meters on the left, the rest on the right. */
  function bigBeside(W, H, m, g) {
    const roomW = W - 2 * g;
    const roomH = H - m.top - 2 * g;
    // the rest as narrow as it can be while it fits the height (a long title takes fewer lines on a wider column)
    for (let panel = clamp(MIN_PANEL, BIG_PANEL * (roomW - g), MAX_TEXT * 1.125); panel <= roomW - g - 160; panel += 40) {
      const height = Math.max(0, Math.min((roomW - g - panel - m.mg) / PAIR, roomH - m.note));
      const width = Math.floor(height * PAIR + m.mg);
      if (m.infoAt(roomW - g - width) + m.transport + m.scrub + m.actions + 3 * g <= roomH) {
        return { wide: true, gap: g, big: width, panel: roomW - g - width, size: height, ok: height >= MIN_BIG };
      }
    }
    return { wide: true, gap: g, big: 0, panel: roomW, size: 0, ok: false };
  }

  function solveAt(W, H, stage, measure, scale) {
    if (stage === 'meters') {
      const g = gap(W, H, W > H, scale);
      const across = bigAcross(W, H, measure(false, true), g);
      const gw = gap(W, H, true, scale);
      const beside = W - 3 * gw - MIN_PANEL >= 160 ? bigBeside(W, H, measure(true, false), gw) : null;
      return beside && beside.size > across.size ? beside : across;
    }
    const one = coverOne(W, H, measure(false, false), gap(W, H, false, scale));
    const gw = gap(W, H, true, scale);
    const two = W - 2 * gw > MIN_PANEL * 1.5 ? coverTwo(W, H, measure(true, false), gw) : null;
    if (two && two.aligned && two.art >= 120 && two.size >= one.size) return two;
    return one;
  }

  /**
   * The layout for a screen W x H (the Now Playing screen's box, top bar included) showing the cover or the big meters.
   * measure(wide, across): sets that layout on the page and gives its measures: top (the top bar's height), scrub (the
   * waveform and its times), wave (the waveform), transport, actions (the volume row), mg (between the two meters),
   * note (under the meters, 0 when none), none (true: no small meters, whatever the room), infoAt(width) (the title block at that width).
   * Gives: wide (two columns), halves (a phone on its side: the cover alone in one of them), across (big meters above the rest), gap, art, panel (the text column's width), meters
   * (the small meters' height, 0: none), big (the big meters' width), and on two columns beside the cover: aligned
   * (panelH, pad: the right column's height, the room under the volume row), split (room between the text and the buttons).
   */
  function solve({ W, H, stage, measure }) {
    if (stage !== 'meters' && W > H && H <= PHONE) {
      for (const scale of SCALES) {
        const r = coverHalves(W, H, measure(true, false), gap(W, H, true, scale));
        if (r.ok) return r;
      }
    }
    let best = null;
    for (const scale of SCALES) {
      const r = solveAt(W, H, stage, measure, scale);
      if (r.ok) return r;
      if (!best || r.size > best.size) best = r;
    }
    return best;
  }

  /**
   * The meters of an episode: its levels come while it plays, or never. `t`: the track that plays, `chosen`: 'meters' or
   * 'cover', `kept`: there was a place for them already while this one played.
   * Gives `stage`, what the big area shows, and `small`: 'there', 'kept' (their place is free, as large as they will be) or 'none'.
   * `button`: 'there', 'kept' or 'none' too. When they do not come after all, a place that was kept stays: nothing moves while somebody looks.
   */
  function episode(t, chosen, kept) {
    if (t.meters) return { stage: chosen, small: 'there', button: 'there' };
    const wait = !!t.meters_coming || kept;
    return { stage: 'cover', small: wait && chosen === 'cover' ? 'kept' : 'none', button: wait ? 'kept' : 'none' };
  }

  return { solve, episode, gap, METER, MIN_METERS, MIN_PANEL };
})();

if (typeof module !== 'undefined') module.exports = NpLayout;

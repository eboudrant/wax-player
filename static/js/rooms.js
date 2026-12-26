// The setting Queue, "Automatic": who opens wax-player sees what plays at home. A browser that plays music itself stays on its own.
// Only as the page is opened, before the bar is drawn: never under a finger. Showing a room is only naming it (WaxZone): nothing starts,
// stops or moves, unlike choosing a device. tests/rooms.test.js.
const Rooms = (() => {
  const OWN_FOR = 15 * 60 * 1000;  // this browser's own music, paused for less: it stays
  const WAIT = 1000;  // no answer by then: the page stays where it was
  const PLAYED = 'wp.playedHere';

  /** The room to show, or '' to stay. `answer`: /api/playing; `at`: the device this page was on; `played`: when music last played here. */
  function pick(answer, { at, played, now }) {
    if (!answer?.queue_auto || !answer.known || (played <= now && now - played < OWN_FOR)) return '';
    const rooms = (answer.devices || []).filter(d => d.playing);
    return rooms.length && !rooms.some(d => d.udn === at) ? rooms[0].udn : '';
  }

  let noted = 0;
  /** Music plays in this browser (browser-player.js, at each sync). */
  function playedHere() {
    if (Math.abs(Date.now() - noted) < 5000) return;
    noted = Date.now();
    try { localStorage.setItem(PLAYED, String(noted)); } catch (e) { /* no room: as if it had not played */ }
  }

  async function asOpened() {
    const at = WaxZone.get();
    const played = Number(localStorage.getItem(PLAYED)) || 0;
    const answer = await Promise.race([
      apiGet('/api/playing').catch(() => null),
      new Promise(done => setTimeout(done, WAIT, null)),
    ]);
    const udn = pick(answer, { at, played, now: Date.now() });
    if (udn && WaxZone.get() === at) WaxZone.set(udn);  // not when a device was chosen meanwhile
  }

  return { pick, playedHere, asOpened };
})();

if (typeof module !== 'undefined') module.exports = Rooms;

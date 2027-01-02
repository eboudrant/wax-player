// The setting Queue, "Automatic": who opens wax-player sees what plays at home. A browser that plays music itself stays on its own.
// Only as the page is opened, before the bar is drawn: never under a finger. Showing a room is only naming it (WaxZone): nothing starts,
// stops or moves, unlike choosing a device. tests/rooms.test.js.
const Rooms = (() => {
  const OWN_FOR = 15 * 60 * 1000;  // this browser's own music, paused for less: it stays
  const WAIT = 1000;  // no answer by then: the page stays where it was
  const PLAYED = 'wp.playedHere';

  /** Whether a client that is opened begins with itself: only one that is new and chose nothing. One that was used before stays with the device it showed, and a tablet on a
   *  stand is there for the hi-fi. The same for every client: `first` in shared/cases/play-here.json. */
  const beginsHere = ({ isNew, chosen, can, stand }) => !!(isNew && !chosen && can && !stand);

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
    if (typeof OUTSIDE !== 'undefined' && OUTSIDE) return;  // no room of the house there
    const late = new Promise(done => setTimeout(done, WAIT, null));
    const me = BrowserPlayer.udn;
    let here = beginsHere({ isNew: waxClientIsNew, chosen: WaxZone.get(), can: BrowserPlayer.can, stand: NowPlaying.isStand() });
    if (here) {  // one queue for everyone: the common device, as the house chose it
      const devices = await Promise.race([apiGet('/api/renderers').catch(() => null), late]);
      here = !!devices && devices.queue_mode !== 'shared';
      if (!devices) WaxZone.later();
      else if (here) WaxZone.begin();  // only named: no queue comes along, and nothing is changed for anybody else
    } else if (WaxZone.began() && WaxZone.get() !== me) {
      here = true;
      WaxZone.show(me);  // from a room that was only shown, back to itself. Another tab that looks at that room stays there
    }
    // the server has to meet a new one before it is asked what plays there: else the bar would say "Choose a device" for some seconds
    const met = here ? BrowserPlayer.meet() : BrowserPlayer.started;
    const at = WaxZone.get();
    const played = Number(localStorage.getItem(PLAYED)) || 0;
    // the browser's own first sync too: music that was cut by closing the page goes on here, however long ago that was
    const answer = await Promise.race([
      apiGet('/api/playing').catch(() => null).then(a => (a?.queue_auto || here ? met.then(() => a) : null)).catch(() => null),
      late,
    ]);
    if (!answer || BrowserPlayer.playing()) return;
    const udn = pick(answer, { at, played, now: Date.now() });
    if (!udn || WaxZone.get() !== at) return;  // a device was chosen meanwhile
    try { WaxZone.show(udn); } catch (e) { /* no room to remember it: it stays, and the page opens all the same */ }
  }

  return { beginsHere, pick, playedHere, asOpened };
})();

if (typeof module !== 'undefined') module.exports = Rooms;

// What a device is, for its icon: a phone, a tablet, a computer, or a player of the house (''). From what the server says of it already
// (server/browser.py): a client says what it is (`model`), a browser's name tells it ("Safari on iPad"). An Android tablet's browser says only
// "Android": it is shown as a phone. No maker's logo.

const DeviceKinds = (() => {
  const ICONS = { '': 'bi-speaker', phone: 'bi-phone', tablet: 'bi-tablet-landscape', computer: 'bi-laptop' };

  /** By a browser's name, as the page or the server's sign-in gives it. */
  const named = name => (/iPad/.test(name) ? 'tablet' : /iPhone|Android/.test(name) ? 'phone' : 'computer');

  /** `r`: a device of /api/renderers, or the player's. */
  const of = r => (!r?.browser ? '' : r.model === 'Phone' ? 'phone' : r.model === 'Tablet' ? 'tablet' : named(r.name || ''));

  /** `chosen`: filled, as the speaker is. A tablet lies down: upright it looks like the phone when it is this small. */
  const icon = (kind, chosen = false) => (ICONS[kind] || ICONS['']) + (chosen ? '-fill' : '');

  /** Another screen's device, in a few words. */
  const says = r => ({ phone: 'Plays on that phone', tablet: 'Plays on that tablet' })[of(r)] || 'A web browser on another screen';

  /** Whether it was closed or left: known of the device that this page plays on. A player of the house has words of its own (asleep, not answering). */
  const gone = (r, player) => !!r?.browser && player?.renderer?.udn === r.udn && player.connected === false;

  return { named, of, icon, says, gone };
})();

if (typeof module !== 'undefined') module.exports = DeviceKinds;

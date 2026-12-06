// Demo site: a strip above the app saying what this is, where the album data and covers come from, with a reset
// button (added to app.html by demo/build.py).
(function () {
  const bar = document.createElement('div');
  bar.id = 'demo-banner';
  bar.style.cssText = 'background:#2a2a2a;color:#d1c5b8;font:12px/1.4 Manrope,system-ui,sans-serif;text-align:center;padding:6px 12px;' +
    'border-bottom:1px solid rgba(78,69,60,.4)';
  bar.innerHTML = 'Demo: pretend devices, nothing plays out loud; your changes stay in this browser. ' +
    'Album data <a href="https://musicbrainz.org" style="color:#fddcb1">MusicBrainz</a>, covers ' +
    '<a href="https://coverartarchive.org" style="color:#fddcb1">Cover Art Archive</a>. ' +
    '<button id="demo-reset" style="color:#fddcb1;background:none;border:0;padding:0;font:inherit;text-decoration:underline;cursor:pointer">Reset</button>' +
    ' · <a href="https://github.com/eboudrant/wax-player" style="color:#fddcb1">Get wax-player</a>';
  document.body.prepend(bar);
  sessionStorage.removeItem('wax-demo-tries');  // the app is running: the loader's retry count starts over
  document.getElementById('demo-reset').addEventListener('click', async () => {
    await fetch('__demo/reset', { method: 'POST' });
    location.hash = '#library';
    location.reload();
  });
})();

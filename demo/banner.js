// Demo site: a strip above the app saying what this is and whose music plays, with a reset button (added to app.html by demo/build.py).
(function () {
  const bar = document.createElement('div');
  bar.id = 'demo-banner';
  bar.style.cssText = 'background:#2a2a2a;color:#d1c5b8;font:12px/1.4 Manrope,system-ui,sans-serif;text-align:center;padding:6px 12px;' +
    'border-bottom:1px solid rgba(78,69,60,.4)';
  const link = (url, text) => `<a href="${url}" target="_blank" rel="noopener" style="color:#fddcb1;text-decoration:underline">${text}</a>`;
  bar.innerHTML = 'Demo: it plays in this browser. ' +
    `Music: ${link('https://kimikoishizaka.bandcamp.com', 'Kimiko Ishizaka')} and ${link('https://chriszabriskie.bandcamp.com', 'Chris Zabriskie')}, ` +
    `${link('https://creativecommons.org/licenses/by/4.0/', 'CC BY 4.0')}, ${link('https://github.com/eboudrant/wax-player/blob/main/demo/demo-music/v2/CREDITS.md', 'credits')}. ` +
    '<button id="demo-reset" style="color:#fddcb1;background:none;border:0;padding:0;font:inherit;text-decoration:underline;cursor:pointer">Reset</button>' +
    ' · <a href="https://github.com/eboudrant/wax-player" style="color:#fddcb1;text-decoration:underline">Get Wax Player</a>';
  document.body.prepend(bar);
  sessionStorage.removeItem('wax-demo-tries');  // the app is running: the loader's retry count starts over
  document.getElementById('demo-reset').addEventListener('click', async () => {
    await fetch('__demo/reset', { method: 'POST' });
    location.hash = '#library';
    location.reload();
  });
})();

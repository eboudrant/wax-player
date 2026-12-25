// The install guide's form (demo/install.js): the project's file it writes. node --test tests/install-page.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');
const { composeFile, formError, tidy } = require('../demo/install.js');

const guide = fs.readFileSync(path.join(__dirname, '../docs/install-synology.md'), 'utf8');
const example = guide.match(/```yaml\n([\s\S]*?)```/)[1];
const NAS = { music: '/volume1/music', data: '/volume1/docker/wax-player-data', tz: 'America/New_York' };
const bare = text => text.split('\n').map(l => l.replace(/\s+#.*$/, '')).filter(l => l.trim()).join('\n') + '\n';

test('the guide\'s own settings give the guide\'s own file, without the remarks', () => {
  assert.equal(composeFile(example, NAS), bare(example));
});

test('each setting goes where it belongs, and nothing else changes', () => {
  const out = composeFile(example, { music: '/volume2/sound', data: '/volume3/docker/wax', tz: 'Europe/Paris' });
  assert.deepEqual(out.split('\n').filter(l => l.startsWith('      - ')), [
    '      - TZ=Europe/Paris', '      - MUSIC_DIR_DISPLAY=/volume2/sound', '      - HTTP_PORT=8780',
    '      - /volume2/sound:/music:ro', '      - /volume3/docker/wax:/data',
    '      - wax-player-code:/code',
  ]);
  assert.ok(out.endsWith('\nvolumes:\n  wax-player-code:\n'), 'the volume is declared');
  assert.match(out, /image: eboudrant\/wax-player:base-\d{4}\.\d+\n/);
});

test('names that YAML or Compose would read another way are quoted', () => {
  const out = composeFile(example, { ...NAS, music: '/volume1/My "Music" #1 $HOME' });
  assert.ok(out.includes('- "/volume1/My \\"Music\\" #1 $$HOME:/music:ro"'), out);
  assert.ok(composeFile(example, { ...NAS, music: '/volume1/Été' }).includes('- "/volume1/Été:/music:ro"'));
});

test('what cannot work is said', () => {
  assert.equal(formError(NAS), null);
  assert.equal(formError({ ...NAS, music: 'music' })[0], 'music');
  assert.equal(formError({ ...NAS, music: '/volume1' })[0], 'music', 'a whole volume is not a music folder');
  assert.equal(formError({ ...NAS, music: '/volume1/a:b' })[0], 'music');
  assert.equal(formError({ ...NAS, data: '/volume1/music/data' })[0], 'data', 'inside the read-only folder');
  assert.equal(formError({ ...NAS, tz: 'Paris time' })[0], 'tz');
  assert.equal(tidy(' /volume1/music/ '), '/volume1/music');
});

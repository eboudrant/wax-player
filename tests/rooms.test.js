// Run: node --test tests/rooms.test.js
const test = require('node:test');
const assert = require('node:assert');
const Rooms = require('../static/js/rooms.js');

const MIN = 60 * 1000, NOW = 1e12;
const [KITCHEN, LIVING] = ['uuid:kitchen', 'uuid:living'];
const answer = (playing, over = {}) => ({
  queue_auto: true, known: true, devices: [LIVING, KITCHEN].map(udn => ({ udn, name: udn, playing: playing.includes(udn), ours: true })), ...over,
});
const pick = (a, over = {}) => Rooms.pick(a, { at: 'browser:me', played: 0, now: NOW, ...over });

test('the room that plays is shown', () => {
  assert.equal(pick(answer([KITCHEN])), KITCHEN);
  assert.equal(pick(answer([KITCHEN]), { at: LIVING }), KITCHEN, 'also from a room that does not play');
  assert.equal(pick(answer([KITCHEN]), { at: '' }), KITCHEN);
});

test('several play: the one last shown here, else the one chosen last, which the server says first', () => {
  assert.equal(pick(answer([LIVING, KITCHEN]), { at: KITCHEN }), '', 'it stays');
  assert.equal(pick(answer([LIVING, KITCHEN])), LIVING);
});

test('it stays where it was', () => {
  assert.equal(pick(answer([])), '', 'nothing plays');
  assert.equal(pick(null), '', 'no answer in time');
  assert.equal(pick(answer([KITCHEN], { known: false })), '', 'the server has just started');
  assert.equal(pick(answer([KITCHEN], { queue_auto: false })), '', 'another setting');
});

test('music of its own keeps this browser on itself for 15 minutes', () => {
  assert.equal(pick(answer([KITCHEN]), { played: NOW - 2000 }), '');
  assert.equal(pick(answer([KITCHEN]), { played: NOW - 14 * MIN }), '');
  assert.equal(pick(answer([KITCHEN]), { played: NOW - 15 * MIN }), KITCHEN);
  assert.equal(pick(answer([KITCHEN]), { played: NOW + 60 * MIN }), KITCHEN, 'a clock that was wrong does not keep it for ever');
});

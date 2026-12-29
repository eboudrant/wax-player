// The boxes for the digits of a PIN (static/js/numberboxes.js): what a change of the one field means.
const test = require('node:test');
const assert = require('node:assert/strict');
const { read } = require('../static/js/numberboxes.js');

test('typed, deleted, filled at once: which digits there are, and whether the last was typed by itself', () => {
  for (const [value, before, now, byItself, why] of [
    ['4', '', '4', true, 'the first'],
    ['•••1', '482', '4821', true, 'the last'],
    ['••', '482', '48', false, 'one deleted from the end'],
    ['', '482', '', false, 'all deleted'],
    ['•', '482', '4', false, 'several deleted'],
    ['4821', '', '4821', false, 'filled at once'],
    ['••21', '48', '4821', false, 'the rest at once'],
    ['4821', '99', '4821', false, 'another one over it'],
    ['•x', '4', '4', false, 'a letter'],
    ['٤', '', '', false, 'a digit of another script'],
    ['••••5', '4821', '4821', false, 'one too many'],
    ['•7•', '48', '487', true, 'typed between the dots: it is still the last'],
    ['7', '482', '7', false, 'one typed over all of them'],
  ]) assert.deepEqual(read(value, before, 4), [now, byItself], why);
});

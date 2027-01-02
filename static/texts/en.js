// The page's texts in English, the language that the others are made from. Keys by the part of the page; how they are used: static/js/texts.js.
// A text is a whole sentence. The one exception is {when} of the sleep timer, a piece that French and Spanish can put there as it is: do not copy it.
// A note for who translates stands above a text that needs one: where it is, what a value is, whether it is only spoken by a screen reader.
Texts.add('en', {
  // ── the sleep timer, in the device picker and in the ... menu (static/js/sleep.js) ──
  'sleep.timer': 'Sleep timer',
  'sleep.off': 'Off',
  'sleep.turn_off': 'Turn off',
  // a button: so many minutes from now. As short as it can be
  'sleep.minutes': '{n} min',
  // the same in the menu, where there is room
  'sleep.in_minutes_long': { one: 'In {n} minute', other: 'In {n} minutes' },
  'sleep.this_track': 'This track',
  'sleep.this_episode': 'This episode',
  'sleep.this_album': 'This album',
  'sleep.after_this_track': 'After this track',
  'sleep.after_this_episode': 'After this episode',
  'sleep.after_this_album': 'After this album',
  // {when} in the sentences below, and alone at the end of the line "Sleep timer"
  'sleep.when_soon': 'in a minute',
  'sleep.when_minutes': 'in {n} min',
  'sleep.when_track': 'after this track',
  'sleep.when_episode': 'after this episode',
  'sleep.when_album': 'after this album',
  // what will happen, and when: {when} is one of the five above, {device} the name that somebody gave a device
  'sleep.pauses_when': 'The music pauses {when}',
  'sleep.sleeps_when': '{device} goes to sleep {when}',
  'sleep.pauses_on_when': 'The music on {device} pauses {when}',
  // the same before a time is chosen: the times follow as buttons
  'sleep.pauses_after': 'The music pauses after:',
  'sleep.sleeps_after': '{device} goes to sleep after:',
  'sleep.pauses_on_after': 'The music on {device} pauses after:',
  // shown when the pointer rests on the moon beside a device's name
  'sleep.mark': 'Sleep timer: {when}',
  // the power button of a device. Spoken, and shown when the pointer rests on it
  'sleep.put_to_sleep': 'Put to sleep: {device}',
  'sleep.wake': 'Wake: {device}',
  // the same button when music plays there: a second tap says yes
  'sleep.stop_and_sleep': 'Stop and sleep',
  // spoken only: the device is on its way
  'sleep.one_moment': 'One moment',
  'sleep.no_answer': 'The device did not answer',
});

// The page's texts in English, the language that the others are made from. Keys by the part of the page; how they are used: static/js/texts.js.
// A text is a whole sentence. The exceptions are {when} of the sleep timer and of Wax Everywhere, {weekdays} and {slot} of the
// statistics, {detail} of the timing and {first} of the device test, and sets.can_compare, compare.the_left and compare.the_right, pieces that French and
// Spanish can put there as they are: do not copy them.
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

  // ── for all parts: lengths of time, sizes, counts ──
  // {n} may have a decimal: "1.5 h"
  'time.hours': '{n} h',
  'time.minutes': '{n} min',
  'time.days': { one: '{n} day', other: '{n} days' },
  'time.minutes_ago': '{n} min ago',
  'time.hours_ago': '{n} h ago',
  'size.b': '{n} B',
  'size.kb': '{n} KB',
  'size.mb': '{n} MB',
  'size.gb': '{n} GB',
  'size.tb': '{n} TB',
  'count.tracks': { one: '{n} track', other: '{n} tracks' },
  'count.albums': { one: '{n} album', other: '{n} albums' },

  // ── statistics (static/js/stats.js) ──
  'stats.stats': 'Stats',
  'stats.listening': 'Listening',
  'stats.library': 'Library',
  // the time that is shown: buttons
  'stats.all_time': 'All time',
  'stats.last_year': '12 months',
  'stats.last_month': '30 days',
  'stats.last_week': '7 days',
  'stats.not_loaded': 'Could not load the statistics.',
  'stats.library_not_loaded': 'Could not load the library statistics.',
  'stats.none_yet': 'No plays yet. A track counts once you have heard half of it, or 4 minutes.',
  'stats.none_in_period': 'No plays in this period. A track counts once you have heard half of it, or 4 minutes.',
  'stats.library_empty': 'The library is empty: add a music folder in Settings.',
  // small words under a large number, each on a tile of its own
  'stats.tile_heard': 'heard',
  'stats.tile_plays': 'plays',
  'stats.tile_tracks': 'tracks',
  'stats.tile_albums': 'albums',
  'stats.tile_artists': 'artists',
  'stats.tile_on_disk': 'on disk',
  'stats.tile_of_music': 'of music',
  'stats.tile_liked_albums': 'liked albums',
  'stats.tile_liked_tracks': 'liked tracks',
  'stats.tile_tagged_albums': 'tagged albums',
  'stats.tile_info_found': 'albums with info',
  'stats.tile_never_played': 'albums never played',
  'stats.tile_no_cover': 'albums without cover',
  'stats.tile_busiest_day': 'busiest day',
  'stats.tile_current_streak': 'current streak',
  'stats.tile_longest_streak': 'longest streak',
  'stats.tile_longest_session': 'longest session',
  'stats.tile_skipped': 'skipped',
  'stats.tile_completion': 'heard on average',
  'stats.tile_full_albums': 'albums start to finish',
  'stats.tile_sessions': 'sessions',
  // headings
  'stats.top_albums': 'Top albums',
  'stats.top_tracks': 'Top tracks',
  'stats.top_artists': 'Top artists',
  'stats.recent': 'Recently played',
  'stats.formats': 'Formats',
  'stats.quality': 'Audio quality',
  'stats.resolutions': 'Lossless resolutions',
  'stats.decades': 'Decades',
  'stats.genres': 'Genres',
  'stats.most_albums': 'Most albums',
  'stats.added': 'Added to the library',
  'stats.collection': 'Your collection',
  // the largest album, the longest track: not the records one plays
  'stats.records': 'Records',
  'stats.folders': 'Folders',
  'stats.over_time': 'Over time',
  'stats.when': 'When you listen',
  'stats.ages': 'New or old music',
  'stats.of_library': 'Of your library',
  'stats.skips': 'Skips and completion',
  'stats.most_skipped': 'Most skipped',
  'stats.full': 'Played start to finish',
  // a line under a heading
  'stats.added_note': 'By the date of the files.',
  'stats.genres_note': 'By time heard.',
  'stats.decades_note': 'Of the release.',
  'stats.ages_note': 'How old the album was when you played it.',
  'stats.no_genres': 'No genre tags.',
  'stats.no_skipped': 'No track skipped twice.',
  'stats.no_full': 'No album played start to finish yet.',
  'stats.longest_album': 'longest album',
  'stats.longest_track': 'longest track',
  'stats.albums_heard': 'Albums heard',
  'stats.tracks_heard': 'Tracks heard',
  // two numbers: "12 of 340"
  'stats.of': '{n} of {total}',
  // what the server calls a group. A decade: {year} is 1990
  'stats.decade': '{year}s',
  'stats.unknown': 'Unknown',
  'stats.hires': 'Hi-res',
  'stats.cd': 'CD quality',
  'stats.lossy': 'Lossy',
  // the age of an album when it was played
  'stats.age_same': 'Same year',
  'stats.age_1': '1 to 4 years',
  'stats.age_5': '5 to 19 years',
  'stats.age_20': '20 to 49 years',
  'stats.age_50': '50 years or more',
  // the chart over time. "Auto": Wax Player chooses among the four below
  'stats.grain_auto': 'Auto',
  'stats.grain_day': 'Day',
  'stats.grain_week': 'Week',
  'stats.grain_month': 'Month',
  'stats.grain_year': 'Year',
  'stats.per_day': 'Time heard per day',
  'stats.per_week': 'Time heard per week',
  'stats.per_month': 'Time heard per month',
  'stats.per_year': 'Time heard per year',
  // {date} is the week's Monday
  'stats.week_of': 'Week of {date}',
  'stats.nothing_played': 'Nothing played',
  // spoken only: the same numbers as a table, its columns' names, and a sentence under it
  'stats.col_heard': 'Time heard',
  'stats.col_tracks': 'Tracks',
  'stats.col_weekday': 'Weekday',
  // "Times": the days, weeks, months or years of the table
  'stats.empty_left_out': 'Times without music are left out.',
  // spoken only: what the chart is
  'stats.heatmap_about': 'Time heard by weekday and hour',
  // {weekdays} in the two below: every Monday, not one
  'stats.mondays': 'Mondays',
  'stats.tuesdays': 'Tuesdays',
  'stats.wednesdays': 'Wednesdays',
  'stats.thursdays': 'Thursdays',
  'stats.fridays': 'Fridays',
  'stats.saturdays': 'Saturdays',
  'stats.sundays': 'Sundays',
  // above a time, when the pointer is on a square: "Mondays, 9 PM"
  'stats.slot': '{weekdays}, {hour}',
  // {slot} in the sentence below
  'stats.slot_at': '{weekdays} at {hour}',
  'stats.peak': 'Most often around {hour}; busiest slot {slot}.',
  // on both sides of five squares that grow lighter: less music, more music
  'stats.less': 'Less',
  'stats.more': 'More',
  // spoken only: what the bar is
  'stats.outcomes_about': 'How tracks ended',
  // with a share: "Skipped 12%"
  'stats.finished': 'Played to the end',
  'stats.skipped': 'Skipped',
  'stats.stopped': 'Stopped',
  'stats.with_share': '{what} {share}',

  // ── for all parts: buttons ──
  'common.close': 'Close',
  'common.cancel': 'Cancel',
  'common.save': 'Save',
  'common.start': 'Start',
  'common.stop': 'Stop',
  'common.try_again': 'Try again',

  // ── the jam: friends add songs to what plays at home (static/js/jam.js) ──
  // the list of the songs to come
  'queue.up_next': 'Up next',
  // the button of that list while a jam runs: spoken, and shown when the pointer rests on it. {n} counts who started it, too
  'jam.up_next': { one: 'Up next, a jam with one person', other: 'Up next, a jam with {n} people' },
  'jam.start': 'Start a jam',
  'jam.no_answer': 'No answer: try again',
  // spoken only, at a song
  'jam.added_by': 'Added by {name}',
  // the line above the list: "Jam on Living Room · 3 people"
  'jam.jam': 'Jam',
  'jam.jam_on': 'Jam on {device}',
  'jam.only_you': 'only you',
  'jam.only_name': 'only {name}',
  'jam.people': { one: '{n} person', other: '{n} people' },
  'jam.show_code': 'Show code',
  // the window
  'jam.yours': 'Your jam',
  // its name, as guests see it: {name} is who started it
  'jam.title': '{name}\'s jam',
  'jam.friends_see': 'Friends see: {title}',
  'jam.change_name': 'Change the name',
  'jam.your_name': 'Your name for your friends',
  // spoken only: what the square code is
  'jam.code_about': 'The code for your guests',
  'jam.scan': 'Scan to add music',
  'jam.minutes_left': { one: 'New guests for {n} more minute', other: 'New guests for {n} more minutes' },
  'jam.last_minute': 'New guests for less than a minute',
  'jam.closed': 'Nobody new can join now. Who is in stays in.',
  'jam.new_code': 'Show a new code',
  'jam.guests_about': 'Guests can search your music. They cannot play or download it on their phone.',
  // a heading above the list of people
  'jam.who': 'In the jam',
  'jam.you': 'You',
  // beside a guest's name: how many songs they added
  'jam.added': 'added {n}',
  'jam.just_joined': 'just joined',
  'jam.remove': 'Remove',
  'jam.remove_name': 'Remove {name}',
  'jam.remove_ask': 'Remove {name}? Their waiting songs go too. For other guests, show a new code.',
  'jam.may_skip': 'Guests may skip',
  'jam.end': 'End the jam',
  'jam.end_ask': 'End the jam? The songs that wait stay in your queue.',
  'jam.ends_itself': 'It ends by itself after 6 hours',
  'jam.over': 'The jam is over',

  // ── the timing of the meters: clicks play, and somebody taps along (static/js/calibrate.js) ──
  'time.milliseconds': '{n} ms',
  'timing.title': 'Timing of {device}',
  'timing.intro': 'A click plays on {device} for about 20 seconds: a few seconds of quiet, then one click a second. Tap along with the clicks, in rhythm, as you hear them.',
  'timing.comes_back': 'What plays now stops and comes back afterwards, at the same place.',
  // {source}: a radio station or another app, or the text below
  'timing.stops': '{source} on {device} stops and does not come back by itself.',
  'timing.another_source': 'Another source',
  'timing.volume': 'The click plays at the volume set now: turn it down first if you need to.',
  'timing.starting': 'Starting…',
  // a countdown in seconds
  'timing.get_ready': 'Get ready: the clicks start in {n}…',
  'timing.tap_along': 'Tap along with the clicks',
  // a very large button, to tap in time. It is spoken as the text 'timing.tap_along' above, which must have this very word in it, in every language:
  // who speaks to the computer says the word that is seen. The same for every button whose spoken name is longer than the word on it
  'timing.tap': 'Tap',
  'timing.about': 'about {ms}',
  'timing.too_few': 'Not enough taps to measure.',
  // {ms}: "40 ms". {detail}: the text in brackets below
  'timing.after': '{device} plays the sound {ms} after its count {detail}.',
  'timing.before': '{device} plays the sound {ms} before its count {detail}.',
  'timing.detail': { one: '({n} tap, within {ms})', other: '({n} taps, within {ms})' },
  'timing.every_click': 'Tap along with every click, from the first ones.',
  'timing.irregular': 'The taps were irregular: try again, tapping steadily with the beat.',
  'timing.save': 'Save as timing',
  'timing.saved': 'Timing of {device} set to {ms}',
  'timing.stopped': 'The calibration stopped',

  // ── the device test: soft sounds play on a device, and somebody says what they hear (static/js/devicetest.js) ──
  'devicetest.title': 'Test this device',
  'devicetest.name': 'Device test',
  // what is tested, a line each in a list, and the heading while it runs: "Seek…"
  'devicetest.step_pause': 'Pause and resume',
  'devicetest.step_seek': 'Seek',
  'devicetest.step_next': 'Next track',
  'devicetest.step_gapless': 'No gap between tracks',
  'devicetest.step_stop': 'Stop',
  'devicetest.step_volume': 'Volume',
  'devicetest.step_screen': 'Title and picture on its screen',
  'devicetest.step_standby': 'Standby and wake',
  // how it went, after the name of a check
  'devicetest.result_failed': 'does not work',
  'devicetest.result_gap': 'a short gap',
  'devicetest.result_off': 'turned off in the device\'s settings',
  'devicetest.result_no': 'not on this device',
  'devicetest.result_skipped': 'skipped',
  'devicetest.result_untested': 'could not be tried',
  // the result of the whole test: a title and a line under it
  'devicetest.pass': 'All good',
  'devicetest.pass_about': 'Everything Wax Player needs works on this device.',
  'devicetest.limits': 'Works, with limits',
  'devicetest.limits_about': 'Music plays on this device. What does not work is marked below.',
  'devicetest.problems': 'Problems',
  'devicetest.problems_about': 'This device does not play well with Wax Player yet.',
  // the questions, each with its answers on buttons
  'devicetest.yes': 'Yes',
  'devicetest.no': 'No',
  'devicetest.play_again': 'Play again',
  'devicetest.ask_beeps': 'How many beeps did you hear?',
  // no beep at all
  'devicetest.beeps_none': 'None',
  'devicetest.ask_again': 'Once more: how many beeps now?',
  'devicetest.ask_paused': 'Did the tone stop for a moment, then go on?',
  'devicetest.paused_no': 'No, it kept playing',
  'devicetest.paused_stopped': 'It never came back',
  'devicetest.ask_pitch': 'It jumped ahead. Is the tone high or low now?',
  'devicetest.pitch_high': 'High',
  'devicetest.pitch_low': 'Low',
  'devicetest.pitch_none': 'I hear nothing',
  'devicetest.ask_ready': 'Now a gap between two tracks',
  'devicetest.ready_about': 'You will hear one long tone, about 20 seconds. It is two tracks: at the line on the bar, the second takes over. Listen whether the tone breaks off there, even for a moment.',
  'devicetest.ready_play': 'Play it',
  'devicetest.ask_steady': 'Did the tone break off at the line?',
  'devicetest.steady_no': 'No, one long tone',
  'devicetest.steady_gap': 'Yes, for a moment',
  'devicetest.steady_stopped': 'Yes, and it never came back',
  'devicetest.ask_quieter': 'Did it get quieter?',
  // {title}: what the device shows, in English in every language: "Device test"
  'devicetest.ask_screen': 'Does the device\'s own screen show "{title}" and a picture?',
  'devicetest.screen_none': 'It has no screen',
  // spoken only: an image of what the device should show
  'devicetest.screen_about': 'What to look for',
  'devicetest.ask_standby': 'Last one: may it go to standby and wake up again? Its amplifier may click.',
  'devicetest.standby_yes': 'Yes, try it',
  'devicetest.standby_skip': 'Skip',
  // while a sound plays, before its question
  'devicetest.listen': 'Listen: a question follows.',
  'devicetest.listen_pause': 'A low tone plays. In a moment it pauses by itself.',
  'devicetest.listen_seek': 'The tone jumps ahead: listen whether it is high or low.',
  'devicetest.listen_next': 'One long tone. Does it break off at the line?',
  'devicetest.listen_volume': 'A tone, then it should get quieter.',
  'devicetest.listen_stop': 'It goes quiet.',
  'devicetest.now_paused': 'Paused now: it should be quiet.',
  'devicetest.goes_on': 'It goes on: you should hear the tone again.',
  // very small, under a bar that fills while the sound plays: what the mark on it is
  'devicetest.mark_gap': 'second track',
  'devicetest.mark_jump': 'jumps to here',
  'devicetest.mark_quieter': 'turned down here',
  'devicetest.mark_pause': 'paused here',
  // in the same place
  'devicetest.playing': 'Playing…',
  'devicetest.paused': 'paused',
  'devicetest.all_beeps': 'That was all of them',
  // before it starts
  'devicetest.intro': 'Wax Player plays soft beeps on {device} and asks what you hear. It takes about 4 minutes: stay near it.',
  'devicetest.intro_back': 'What plays now stops and comes back afterwards, at the same place.',
  // {first} is the text below, in bold
  'devicetest.intro_amplifier': 'Wax Player cannot change the volume here: {first}, then up until you hear the beeps.',
  'devicetest.amplifier_first': 'turn your amplifier down first',
  'devicetest.intro_volume': 'The volume is never turned up. If it is loud now, turn it down first.',
  'devicetest.intro_private': 'Nothing is sent anywhere. You may send the result yourself afterwards.',
  'devicetest.asleep': '{device} is asleep.',
  'devicetest.wake': 'Wake it up',
  'devicetest.waking': 'Waking up…',
  'devicetest.stop': 'Stop the test',
  'devicetest.stopped': 'Test stopped: your music is back',
  'devicetest.broke_off': 'The test stopped before its end.',
  // after it. {check} is one of the checks above
  'devicetest.check_again': 'Check again: {check}',
  // the button beside each check is a round arrow
  'devicetest.redo_about': 'The round arrow does one check again, on its own.',
  'devicetest.redo_amplifier': 'Turn your amplifier down first.',
  'devicetest.asleep_again': '{device} is asleep: wake it up to check something again.',
  'devicetest.all_again': 'Test everything again',
  'devicetest.not_loaded': 'Could not load the device',
  // the report that somebody can send, which is in English in every language
  'devicetest.send': 'Send the report',
  'devicetest.send_more': 'Send the report…',
  'devicetest.sent_again': 'Report opened on GitHub: again',
  'devicetest.report': 'The report',
  'devicetest.report_about': 'Good or bad, it helps: others see whether this model works, and it can be certified. This is all that is sent:',
  'devicetest.report_volume': 'The volume is off in your device\'s settings. That is your choice, not a fault: the report only says that this model\'s volume can be turned on or off.',
  'devicetest.report_name': 'The model carries the name you see for this device. If that name is personal, do not send the report.',
  // "the maker": of the device, whose own app shows it
  'devicetest.firmware': 'Firmware, if you know it (the maker\'s app says it)',
  'devicetest.firmware_failed': 'The firmware could not be added to the report',
  // "Create" is a button of GitHub, which is in English
  'devicetest.github_about': 'GitHub opens with the report filled in, and you press Create there. You need a GitHub account. The report is public, with your GitHub name.',
  'devicetest.github': 'Open GitHub',
  'devicetest.copy': 'Copy',
  'devicetest.copied': 'Report copied',
  'devicetest.selected': 'Report selected, copy it with the keyboard',
  // models that people tested
  'devicetest.certified': 'Certified for Wax Player',
  'devicetest.certified_limits': 'Works with Wax Player, with limits',
  'devicetest.certified_gap': 'A short gap between tracks',
  'devicetest.certified_off': 'The volume can be turned on or off in the device\'s settings',
  'devicetest.tested_by': { one: 'tested by {n} person', other: 'tested by {n} people' },
  'devicetest.certified_firmware': 'firmware {versions}',
  // {model}: the maker's name for it
  'devicetest.offer': '{model} is not certified yet. Test it? About 4 minutes, soft beeps.',
  'devicetest.offer_test': 'Test it',
  // spoken only: the cross beside that offer
  'devicetest.offer_later': 'Do not ask again for this device',
  // in Settings, after "Device test ·"
  'devicetest.was_pass': 'tested on {day}: all good',
  'devicetest.was_limits': 'tested on {day}: works, with limits',
  'devicetest.was_problems': 'tested on {day}: problems',
  'devicetest.not_certified': 'not certified yet.',
  'devicetest.what_it_is': 'What works with Wax Player: about 4 minutes, soft beeps',
  'devicetest.test_again': 'Test again',

  // ── for all parts: more words ──
  'common.remove': 'Remove',
  'common.done': 'Done',
  'common.change': 'Change',
  'common.saved': 'Saved',
  'common.copied': 'Copied',

  // ── Wax Everywhere: listening away from home (static/js/outside.js). Who gets in is at stake here: say exactly the same, nothing softer ──
  // at the top of its page in Settings, with a link to the guide, which is in English
  'outside.about': 'Listen when you are away. People sign in with Google, and only those on your list get in. At home nothing changes.',
  'outside.guide': 'Read the guide first',
  'outside.not_loaded': 'Could not load who comes in from outside.',
  // {when} in this part: one of these two
  'outside.today': 'today, {time}',
  'outside.on_day': 'on {day}',
  'outside.why_pin': 'It closed by itself, because there was no admin PIN any more.',
  'outside.why_update': 'An update left it closed. The switch alone opens it now: turn it on if you want it open.',
  'outside.pin_first': 'First, an admin PIN',
  'outside.pin_about': 'Whoever has it decides who comes in. Without one, that would be anybody at home, so this stays closed.',
  'outside.pin_admin': 'Only an admin can set it: Settings > Profiles says who is one.',
  'outside.pin_set': 'Set an admin PIN',
  // the switch. Other texts quote its name: “Open to the outside”
  'outside.switch': 'Open to the outside',
  // OUTSIDE: a word in a file, in every language
  'outside.forbidden': 'Closed. The project\'s file of this server forbids it, with OUTSIDE. Take that line away there first.',
  'outside.locked_forbidden': 'The project file of this server forbids it. Take OUTSIDE away there first.',
  'outside.locked_steps': 'The steps below come first.',
  'outside.is_on': 'At {host}. Off: closed at once for everybody, music that plays there stops too.',
  'outside.is_ready': 'Closed. On opens port {port} of this server, where everybody signs in.',
  'outside.is_not_ready': 'Closed. The steps below come first.',
  'outside.port_taken': 'Port {port} could not be opened: another program may have it.',
  // where the address leads. {host} is a name such as music.example.com
  'outside.check': 'Check the address',
  'outside.checking': 'Looking where {host} leads.',
  'outside.not_checked': 'Where {host} leads was not checked yet.',
  'outside.checked': 'Checked {when}',
  'outside.found_home_port': 'Port {port} answers at {host}. That is the port for home, without a sign-in: close it on your router now, then check again.',
  'outside.found_http': 'http://{host}, without the s of https, leads to port {home}, the one for home, without a sign-in. Take that way away at your proxy or router now, then check again.',
  'outside.found_home': '{host} leads to port {home}, the one for home, without a sign-in. Send it to port {port} now, then check again.',
  'outside.found_outside': '{host} leads to port {port}, as it should. This was seen from home: check it once with a phone too, its Wi-Fi off.',
  'outside.found_partly_port': 'Not all of it could be checked: {host} leads to port {port}, but something answers at its port {other} too. On a phone, its Wi-Fi off, in a browser that was never at your address, http://{host}:{other} must not open.',
  'outside.found_partly': 'Not all of it could be checked: one way to {host} leads to port {port}, another could not be looked at from here.',
  'outside.found_inside': 'Could not be checked: here at home, {host} leads straight into the house. From outside it may lead elsewhere.',
  'outside.found_other': 'Could not be checked: something else answers at {host} from here. It may be your router\'s own page, or a proxy that does not reach port {port}.',
  // {status}: a number of the web, such as 502
  'outside.found_other_status': 'Could not be checked: something else answers at {host} from here ({status}). It may be your router\'s own page, or a proxy that does not reach port {port}.',
  'outside.found_no_name': 'Could not be checked: this server does not find the name {host} yet. A new name can take an hour to be known at home, and may work elsewhere already: check again later. Is it spelled right?',
  'outside.found_nobody': 'Could not be checked: nobody answers at {host} from here. Many routers do not lead back to their own home.',
  'outside.with_phone': 'Check it with a phone, its Wi-Fi off.',
  'outside.not_trusted': 'Browsers will not trust its certificate: look at your proxy.',
  // setting it up, in four steps
  'outside.step_address': 'The address for outside',
  'outside.step_address_about': 'A name of your own that leads to your home. It begins with https.',
  'outside.step_google': 'Google',
  'outside.step_google_about': 'Make a sign-in for this server at Google.',
  'outside.step_people_about': 'Add yourself: the e-mail address of your Google account, and your profile. Without a list nobody gets in.',
  'outside.step_router': 'Your router and proxy',
  'outside.step_router_about': 'Send the address to port {port} of this server. Never to {home}: that is the door for home, without a sign-in. If something leads there from before, take it away first.',
  'outside.step_router_about_plain': 'Send the address to port {port} of this server. Never to the one you use at home: that is the door for home, without a sign-in. If something leads there from before, take it away first.',
  'outside.address': 'Address',
  // {page}: a link with the text below. "Create client", "Web application", "Authorized redirect URI" and "Add secret" are words on Google's own page:
  // as Google writes them there in your language
  'outside.google_page': 'Google\'s page for sign-ins',
  'outside.google_about': 'On {page}, choose Create client, then Web application. The first time, Google asks for a project and a few details.',
  'outside.google_line': 'Give Google this line, as an Authorized redirect URI',
  'outside.google_copy': 'Copy the line for Google',
  'outside.google_line_later': 'It is shown here once the address is saved.',
  'outside.file_choose': 'Choose Google\'s JSON file',
  // spoken only
  'outside.file': 'Google\'s JSON file',
  'outside.file_paste': 'Or paste its text into either field below.',
  'outside.client_id': 'Client ID, from Google',
  'outside.client_secret': 'Client secret, from Google',
  'outside.paste': 'Paste it here',
  'outside.secret_saved': 'Saved. Paste another one to replace it.',
  'outside.secret_paste': 'Paste it here. It is not shown again.',
  'outside.file_then': 'Save, then delete the file from your downloads: the secret is in it.',
  'outside.file_no_address': 'Both are filled in. Save the address above too: then the file can be checked against it.',
  'outside.file_no_line': 'Both are filled in, but at Google the line above was missing when this file was made. Add it there as an Authorized redirect URI. The file stays good.',
  'outside.file_good': 'Both are filled in, and Google has the line above.',
  'outside.file_no_secret': 'This file has no secret in it. At Google, open the client, choose Add secret, and download the file right then: later it is not in it.',
  'outside.file_other_type': 'This sign-in is of another type. Make one at Google with the type Web application.',
  'outside.file_wrong': 'This is not the file that Google gives for a sign-in. Its name begins with client_secret.',
  'outside.file_set_up': 'It is set up already. To use another file, press Change first',
  'outside.saved_file': 'Saved. Now delete Google\'s file from your downloads',
  'outside.selected': 'Selected: copy it',
  'outside.set_up': 'Set-up',
  'outside.address_google': 'Address and Google',
  'outside.secret_about': 'The client secret is saved and never shown.',
  // the people on the list
  'outside.people': 'Who may come in',
  'outside.nobody': 'Nobody.',
  'outside.shared': 'People with the same profile share its likes, history and playlists.',
  'outside.email': 'E-mail address at Google',
  // spoken only, at a list of profiles
  'outside.listens_as': 'Listens as',
  'outside.profile_of': 'Profile of {address}',
  'outside.no_profile': 'No profile',
  // the button of a form with an address and a profile
  'outside.add': 'Add',
  'outside.add_yourself': 'Add yourself',
  'outside.add_person': 'Add a person',
  'outside.added': 'Added',
  'outside.person_no_profile': 'The profile is gone: choose another one, nobody gets in without.',
  'outside.person_on': { one: 'Signed in on {n} device.', other: 'Signed in on {n} devices.' },
  'outside.person_nowhere': 'Signed in nowhere now.',
  'outside.person_never': 'Has not signed in yet.',
  'outside.remove_name': 'Remove {name}',
  // browsers and devices that are in. Another text quotes this heading: "under Signed in now"
  'outside.signed_in': 'Signed in now',
  // a device or a browser that did not say its name
  'outside.a_device': 'A device',
  'outside.a_browser': 'A browser',
  'outside.device_of': '{name}’s device',
  'outside.unused': 'Not used outside for 90 days: it does not get in there any more.',
  'outside.new': 'New.',
  'outside.let_in': 'Let in from outside by {name}, {day}',
  'outside.last_used': 'Last used {when}',
  'outside.invited': 'Invited {when}',
  'outside.waits': 'Waits for its first time outside, until {day}',
  'outside.device_no_profile': 'The profile is gone: it does not get in.',
  // spoken, on a button that shows "Remove": known to be wrong, as the word that is seen should be in it. Translate each as it is, and do not copy the pair
  'outside.sign_out_name': 'Sign out {name}',
  // a button: an admin has seen this new device
  'outside.seen': 'Seen',
  'outside.seen_name': 'Seen: {name}',
  'outside.unknown': 'Something here that nobody knows? Remove it.',
  'outside.unknown_google': 'Something here that nobody knows? Remove it, then look at your Google account too.',
  'outside.remove_all': 'Remove all',
  'outside.idle_one': '{name} was not used away from home for 30 days or more.',
  'outside.idle': { one: '{n} of these was not used away from home for 30 days or more.', other: '{n} of these were not used away from home for 30 days or more.' },
  'outside.idle_remove': { one: 'Remove it…', other: 'Remove them…' },
  'outside.invite': 'Invite a device',
  'outside.invite_about': 'A person signs in with Google, in a browser. An invited device needs no account.',
  'outside.invite_closed': 'Turn on “Open to the outside” first: an invitation needs it.',
  'outside.invite_locked': 'Turn on “Open to the outside” first.',
  // in the list of Settings, under "Wax Everywhere": "Listen away from home · closed". The next three stand alone beside a red mark
  'outside.sum': 'Listen away from home',
  'outside.sum_closed': 'Closed',
  'outside.sum_open': 'Open, {n} signed in',
  'outside.sum_failed': 'Could not be opened',
  'outside.sum_closed_after': 'closed',
  'outside.sum_open_after': 'open, {n} signed in',
  'outside.sum_failed_after': 'could not be opened',
  // very small marks there
  'outside.badge_error': 'error',
  'outside.badge_new': 'new device',
  // questions before something is done
  'outside.ask_sign_out': 'Sign out {browser}? {name} can sign in again.',
  'outside.this_browser': 'this browser',
  'outside.ask_let_in_stays': 'A device that they let in stays: remove it too if you do not know it.',
  'outside.ask_remove_device': 'Remove {device}? To come back it needs a new invitation.',
  'outside.ask_remove_let_in': 'Remove {device}? {name} can let it in again. To keep them out, remove {address} from the list.',
  'outside.ask_idle': { one: 'Remove this one? Use at home is not counted.', other: 'Remove these {n}? Use at home is not counted.' },
  'outside.ask_idle_used': '{name}: last used {when}',
  'outside.ask_idle_came': '{name}: came in {when}',
  'outside.ask_idle_more': { one: 'and {n} more, all before that', other: 'and {n} more, all before that' },
  'outside.ask_idle_devices': 'An invited device needs a new invitation to listen away from home again.',
  'outside.ask_idle_people': 'People can sign in again.',
  'outside.removed': 'Removed {n}',
  'outside.removed_none': 'Nothing was removed: used again meanwhile',
  'outside.ask_all': 'Remove all {n}? They are signed out at once.',
  'outside.ask_all_devices': 'People can sign in again, invited devices need a new invitation.',
  'outside.ask_all_people': 'They can sign in again.',
  'outside.ask_away': 'Remove {address}? They are signed out everywhere at once.',
  'outside.ask_away_devices': {
    one: '{n} invited device still listens as {name}: remove it too, under Signed in now.',
    other: '{n} invited devices still listen as {name}: remove them too, under Signed in now.',
  },

  // ── an invitation for a device (static/js/invite.js) ──
  'invite.who': 'Who is it for?',
  'invite.for': 'An invitation for {name}',
  // spoken only: what the square code is
  'invite.code_about': 'The code of the invitation for {name}',
  // the device's own camera cannot read it, only Wax Player can
  'invite.how': 'Scan it in Wax Player on the device, not with its camera.',
  'invite.typed': 'No camera? Type this code on it, at home',
  'invite.too_many': 'Too many wrong codes.',
  'invite.too_many_about': 'Make a new invitation. The square code is still good.',
  'invite.new_code': 'New code',
  'invite.works': {
    one: 'It works for {n} more minute, once. Whoever has it gets in as {name}.',
    other: 'It works for {n} more minutes, once. Whoever has it gets in as {name}.',
  },
  'invite.works_last': 'It works for less than a minute, once. Whoever has it gets in as {name}.',
  'invite.closed': 'It is closed to the outside now.',
  'invite.closed_about': 'Open it again, then make a new invitation.',
  'invite.over': { one: 'The {n} minute is over.', other: 'The {n} minutes are over.' },
  'invite.over_about': 'Nobody gets in with the old code any more.',
  'invite.not_good': 'This code is not good any more.',
  'invite.not_good_about': 'Another one was made since, or something was changed.',
  // the device took the invitation at home, and comes in later
  'invite.has_it': '{device} has it',
  'invite.is_in': '{device} is in',
  'invite.has_it_about': 'Open it away from home once, before {day}. From then on it works there.',
  'invite.is_in_about': 'It listens as {name}, away from home too.',
  'invite.wrong_one': 'Is it the wrong one? Remove it.',

  // ── for all parts: a day and a time in one ──
  'time.today_at': 'today at {time}',
  'time.day_at': '{day} at {time}',
  'common.not_now': 'Not now',

  // ── new versions of Wax Player: cards, Settings > Updates, and the questions before one (static/js/updates.js) ──
  // A version is called app-2026.1, what it runs in base-2026.1: these names stay as they are, and so do "Base", and words in a file such as UPDATE_CHECK
  'updates.title': 'Updates',
  'updates.about': 'The version that runs and the latest one. In Docker, the update is a button here.',
  // a version from before these names
  'updates.app_version': 'Wax Player {version}',
  // on a card: a short line, each
  'updates.available': '{version} is available',
  'updates.large_change': 'A large change',
  'updates.you_have': 'You have {version}',
  // a button: to do it
  'updates.update': 'Update',
  'updates.how': 'How to update',
  'updates.whats_new': 'What\'s new',
  'updates.is_out': '{version} is out',
  'updates.base': 'Base',
  'updates.base_fix_card': 'Fixes for what Wax Player runs in',
  'updates.new_version': 'New version',
  'updates.is_running': '{version} is running',
  'updates.is_running_again': '{version} is running again',
  // {when}: "today at 4:05 AM" or "Jan 5 at 4:05 AM"
  'updates.by_debug': 'Installed by the debug access {when}',
  'updates.by_itself': 'Installed by itself {when}',
  'updates.backed_up': 'Your data was backed up first',
  'updates.details': 'Details',
  // the small heading of a card: how it went
  'updates.card_updated': 'Updated',
  'updates.card_back': 'Back',
  'updates.card_failed': 'Update',
  'updates.data_stays': 'Your data stays as it was',
  'updates.nothing_lost': '{version} is running. Nothing was lost.',
  'updates.result_updated': 'From {from} to {to}',
  'updates.result_back': 'Back from {from} to {to}',
  'updates.result_not_started': '{version} did not start',
  'updates.result_repaired': 'Files of {version} were damaged',
  'updates.result_not_installed': '{version} was not installed',
  // in the list of Settings, after the version that runs: "app-2026.1 · up to date"
  'updates.installs_itself': '{version} installs by itself',
  'updates.sum_available': '{version} available',
  'updates.sum_up_to_date': 'up to date',
  'updates.sum_not_checked': 'not checked',
  // the page
  'updates.version': 'Version',
  'updates.app': 'App',
  'updates.running_since': 'Running since {day}',
  'updates.build': 'build {version}',
  'updates.main_image': 'The main image: it changes with every merge',
  'updates.checkout': 'From a checkout: update it with git pull',
  'updates.offline': 'offline mode',
  'updates.not_checked': 'not checked',
  'updates.no_answer': 'GitHub did not answer, tried again later',
  'updates.not_checked_yet': 'not checked yet',
  'updates.offline_docker': 'This server is set to stay offline. To look for new versions, set METADATA_ONLINE=1 in its project file.',
  'updates.offline_plain': 'This server is set to stay offline. To look for new versions, start it without --offline, and without METADATA_ONLINE=0.',
  'updates.locked': 'Turned off in the project file of this server. To turn it on here, take UPDATE_CHECK away there.',
  'updates.is_latest': 'The latest release',
  'updates.latest': 'Latest release',
  'updates.checked_now': 'Checked just now',
  'updates.checked_minutes': { one: 'Checked {n} minute ago', other: 'Checked {n} minutes ago' },
  'updates.checked_hours': { one: 'Checked {n} hour ago', other: 'Checked {n} hours ago' },
  'updates.checked_days': { one: 'Checked {n} day ago', other: 'Checked {n} days ago' },
  'updates.checked_never': 'Not checked yet',
  'updates.check_now': 'Check now',
  'updates.checking': 'Checking…',
  // a switch. Another text quotes its name: "Tell me about new versions"
  'updates.tell_me': 'Tell me about new versions',
  'updates.tell_me_about': 'Checks GitHub once a day, and when you open Settings.',
  'updates.auto': 'Install new versions at night',
  'updates.auto_about': 'When nothing plays. Large changes wait for your click.',
  'updates.auto_needs_check': 'Turn on "Tell me about new versions" first.',
  'updates.auto_only_home': 'You can do this only on your local network.',
  // before a field with a time: "after [04:00]"
  'updates.auto_after': 'after',
  'updates.memory': 'Server memory',
  'updates.memory_day': 'Day',
  'updates.memory_week': 'Week',
  'updates.memory_month': 'Month',
  'updates.memory_quarter': '3 months',
  'updates.memory_loading': 'Loading',
  'updates.memory_none': 'No data yet',
  'updates.memory_failed': 'Could not be loaded',
  'updates.memory_again': 'Try again',
  // {low}, {high}, {mean}, {size}: sizes, as "62 MB"
  'updates.memory_sum': 'Highest {high}, average {mean}, lowest {low}',
  'updates.memory_between': '{mean} ({low} to {high})',
  // {when}: a day and a time
  'updates.memory_point': '{when}: {size}',
  // {from}, {to}: times of the day
  'updates.memory_hour': '{from} to {to}',
  'updates.memory_week_of': 'Week of {day}',
  // {when}: one of the two before, or a day
  'updates.memory_step': '{when}, highest {high}',
  'updates.memory_step_none': '{when}, no data',
  'updates.memory_updated': 'Updated to {version}',
  'updates.memory_restarted': 'Restarted',
  // {last}: one of the two above, or the next one
  'updates.memory_starts': { one: '{n} start: {last}', other: '{n} starts, the last: {last}' },
  'updates.memory_killed': 'Started again after it had ended unexpectedly',
  'updates.memory_killed_at': 'Started again on {when}, after it had ended unexpectedly',
  'updates.memory_high': 'Over {high} for long is worth a look.',
  'updates.memory_holds': 'Files that the system keeps in memory are not counted.',
  'updates.log': 'Server log',
  'updates.log_about': { one: 'What the server did in the last {n} day, to find out what went wrong.', other: 'What the server did in the last {n} days, to find out what went wrong.' },
  'updates.log_save': 'Save the log',
  // {file}: the name of a file, {word}: a word in the container's settings
  'updates.debug': 'Debug access is on: an AI agent that has the key in {file} can look inside this server. It can change nothing. {word} in the container\'s settings turns it off and on.',
  'updates.debug_updates': 'Debug access is on: an AI agent that has the key in {file} can look inside this server, and one with another key may install new versions. It can change nothing else. {word} in the container\'s settings turns it off and on.',
  'updates.log_holds': 'It can name your devices with their addresses, your folders, and a file or album that made trouble. It says when music started or paused, not which, and when somebody signed in from outside. No searches and no passwords.',
  // {day}: a month and a year
  'updates.base_from': 'from {day}',
  'updates.base_what': 'Python and ffmpeg',
  'updates.base_out': '{version} is out: see Update below.',
  'updates.base_old': 'More than a year old: a new one brings their fixes.',
  // a link, after the text above
  'updates.base_how': 'How',
  'updates.base_latest': 'The latest Base',
  // an update on its way
  'updates.step_asked': 'Getting ready {version}',
  'updates.step_downloading': 'Downloading {version}',
  'updates.step_checking': 'Checking {version}',
  'updates.step_starting': 'Starting {version}',
  'updates.music_plays': 'The music keeps playing.',
  'updates.music_stops': 'The music stops for a moment. This page comes back by itself.',
  'updates.on_its_way': '{version} is on its way: the music plays until it is ready',
  'updates.restarting': 'Updating: Wax Player is restarting',
  // by hand. Container Manager is an app of Synology: its words in the three steps as it shows them in your language
  'updates.needs': '{version} needs {base}',
  'updates.needs_base': '{version} needs a new Base',
  'updates.cannot_bring': 'This page cannot bring it. In Container Manager:',
  'updates.by_hand': 'To update to {version}, in Container Manager',
  'updates.backed_up_itself': 'Your data is backed up by itself at the first start.',
  'updates.guide': 'The guide',
  'updates.hand_project': '{project}, open wax-player, {stop}.',
  'updates.hand_yaml': '{yaml}: on the image\'s line, after {name} write {image}.',
  'updates.hand_save': '{save}, Build and start the project.',
  'updates.nas_project': 'Project',
  'updates.nas_stop': 'Stop',
  'updates.nas_yaml': 'YAML Configurations',
  'updates.nas_save': 'Save',
  'updates.docker': 'Not on a Synology? With Docker\'s commands',
  // both lead to commands in the lines below them
  'updates.docker_compose': 'Docker Compose: write {image} after {name} in the file, then',
  'updates.docker_run': 'docker run: these, then the command you installed it with, with this name at its end. Your data stays in its folder.',
  'updates.fix_about': 'Fixes only: Wax Player updates without it too. In Container Manager:',
  // {version} brings it
  'updates.large_this': 'A large change.',
  'updates.large_between': 'It brings a large change, made in {version}.',
  'updates.read_first': 'Read what is new first.',
  'updates.backup_before': 'Your data is backed up before it starts.',
  'updates.none': 'Nothing to update for now.',
  'updates.this_is_latest': 'This is the latest release.',
  'updates.today': 'Today after {time}, when nothing plays.',
  'updates.tomorrow': 'Tomorrow after {time}, when nothing plays.',
  'updates.on_day': '{day} after {time}, when nothing plays.',
  'updates.not_this_one': 'Not this one',
  'updates.update_now': 'Update now',
  'updates.failed_before': 'It did not start last time. If it fails again, {version} comes back by itself.',
  'updates.went_back': 'You went back from it.',
  'updates.left_out': 'You left it out: it waits for your click. The next one installs by itself.',
  'updates.stops_at_end': 'The music stops for a moment at the end. Your data is backed up first.',
  'updates.update_to': 'Update to {version}',
  'updates.only_home': 'An update can only be asked for from the local network.',
  'updates.in_two_minutes': '{version} can be installed in two minutes, once {current} has proved that it runs.',
  'updates.as_installed': 'Update to {version} the way Wax Player was installed.',
  'updates.newer_data': 'Your data was last used with {version}, a newer version than this one.',
  // {file}: the name of a file. Task Scheduler: a part of Synology's system, as it is called there in your language
  'updates.old_task': 'The update task in the NAS\'s Task Scheduler is no longer needed: you can delete it, and {file}.',
  // a heading
  'updates.update_part': 'Update',
  'updates.back_to': 'Go back to {version}',
  'updates.back_about': 'The version before this one is kept.',
  'updates.back': 'Go back',
  'updates.last': 'Last update',
  'updates.show_details': 'Show details',
  // short messages after something was done
  'updates.said_check_on': 'Wax Player tells you about new versions',
  'updates.said_check_off': 'No more checks for new versions',
  'updates.said_auto_on': 'New versions install by themselves, after {time}',
  'updates.said_auto_off': 'New versions wait for your click',
  'updates.said_waits': '{version} waits for your click',
  'updates.said_no_answer': 'GitHub did not answer: try again later',
  'updates.said_latest': 'This is the latest release',
  'updates.said_checking': 'Checking for updates',
  // the questions before it is done, a line each
  'updates.ask': 'Update to {version}?',
  'updates.ask_downloads': '{version} is downloaded and checked while the music plays.',
  'updates.ask_restarts': 'Then Wax Player restarts: the music stops for a moment. Your data is backed up first.',
  'updates.ask_if_not': 'If {version} does not start, {current} comes back by itself.',
  'updates.whats_new_in': 'What\'s new in {version}',
  'updates.ask_back': 'Go back to {version}?',
  'updates.ask_back_restarts': 'Wax Player restarts: the music stops for a moment.',
  'updates.ask_back_data': 'Your data stays as {version} left it. What you played and liked since is kept.',
  'updates.ask_back_again': 'You can update to {version} again later.',
  // {backup}: a link with the text below
  'updates.ask_back_backup': '{backup} is in Settings > Backup, if the data itself looks wrong.',
  'updates.the_backup': 'The backup made before the update',

  // ── the release notes: their own text comes in English (static/js/release-notes.js) ──
  // {title}: of the first thing that is new
  'notes.and_more': { one: '{title}, and {n} more', other: '{title}, and {n} more' },
  // under "What's new in ...", when several releases are told
  'notes.before': { one: 'and in the release before it', other: 'and in the {n} releases before it' },
  // a button: leads to what is new
  'notes.show': 'Show me',
  'notes.also': 'Also',
  // a heading: what will come
  'notes.soon': 'Getting ready',
  'notes.every_change': 'Every change, on GitHub',
  'notes.title': 'Release notes',
  // {older}: a link with the text below
  'notes.older': '{older}, on GitHub',
  'notes.older_releases': 'Older releases',

  // ── for all parts: buttons, and what a track or an album can do ──
  'common.back': 'Back',
  // shown when the pointer rests on it: the key that does the same
  'common.back_esc': 'Back (Esc)',
  'common.open': 'Open',
  'common.undo': 'Undo',
  // a line of a list: one place up or down
  'common.move_up': 'Move up',
  'common.move_down': 'Move down',
  // shown over the six dots of a line: press opens "Move up" and "Move down"
  'common.move_how': 'Move: drag it, press it, or the arrow keys',
  // ── two albums side by side (static/js/compare.js) ──
  // the button, and the page's title
  'compare.title': 'Compare',
  // spoken behind '{n} selected'
  'sets.can_compare': ', you can compare them',
  'compare.loading': 'Loading',
  'compare.failed': 'The albums could not be loaded',
  // {title}: an album
  'compare.left_name': 'Left: {title}',
  'compare.right_name': 'Right: {title}',
  'compare.play_left': 'Play, left: {title}',
  'compare.play_right': 'Play, right: {title}',
  'compare.about_left': 'About the left album: {title}',
  'compare.about_right': 'About the right album: {title}',
  // the names of facts
  'compare.quality': 'Quality',
  'compare.length': 'Length',
  'compare.genre': 'Genre',
  'compare.label': 'Record label',
  'compare.tags': 'Tags',
  'compare.folder': 'Folder',
  'compare.added': 'Added',
  'compare.cover': 'Cover',
  'compare.track_name': 'Tracks',
  // spoken only, the name of the table with the label, the tags, the folder
  'compare.facts_name': 'Facts',
  'compare.play_name': 'Plays',
  'compare.unknown': 'Not known',
  // spoken behind the name of a fact that differs, and behind a value: {value} is the other album's
  'compare.different': 'different',
  'compare.the_left': ', the left one: {value}',
  'compare.the_right': ', the right one: {value}',
  'compare.other_cover': 'Other cover',
  // spoken only, after the sentence at the top
  'compare.tracks_length': { one: '{n} track has another length.', other: '{n} tracks have another length.' },
  'compare.tracks_quality': { one: '{n} track has another quality.', other: '{n} tracks have another quality.' },
  'compare.tracks_place': { one: '{n} track is at another place.', other: '{n} tracks are at another place.' },
  // {names}: names of facts, as "Length, Genre"
  'compare.also': 'Also different: {names}.',
  // the sentence at the top
  'compare.none': 'No track is the same.',
  'compare.some': { one: '{n} track is the same.', other: '{n} tracks are the same.' },
  'compare.only_each': '{left} only on the left, {right} only on the right.',
  'compare.same': { one: 'The same {n} track.', other: 'The same {n} tracks.' },
  'compare.same_one_title': { one: 'The same {n} track, with another title.', other: 'The same {n} tracks, one with another title.' },
  'compare.same_titles': { one: 'The same {n} track, with another title.', other: 'The same {n} tracks, {titles} with another title.' },
  // {title}: a track
  'compare.more_one_left': 'The left one has 1 more: {title}.',
  'compare.more_one_right': 'The right one has 1 more: {title}.',
  'compare.more_left': { one: 'The left one has {n} more.', other: 'The left one has {n} more.' },
  'compare.more_right': { one: 'The right one has {n} more.', other: 'The right one has {n} more.' },
  // a row of the tracks
  'compare.row': 'Row {n}',
  'compare.only_here': 'Only here',
  'compare.not_here': 'Not on this one',
  'compare.other_title': 'Other title',
  'compare.other_length': 'Other length',
  'compare.other_quality': 'Other quality',
  'compare.other_place': 'Other place',
  // the library's tabs and tags in an order of one's own. {name}: a tab or a tag, {n}, {of}: its place
  'order.how': 'Hold, right-click or press Shift+F10 to change the order',
  'order.left': 'Move left',
  'order.right': 'Move right',
  'order.usual': 'Usual order',
  'order.place': '{name}, {n} of {of}',
  'order.not_saved': 'The order could not be saved',
  // record labels that are left out of the list. {name}: a label
  'labels.hide': 'Hide this label',
  'labels.hidden': 'Hidden labels',
  'labels.hidden_about': 'They are not in the list of labels. Their albums stay in your library.',
  'labels.how_many': { one: '{n} label', other: '{n} labels' },
  'labels.is_hidden': '{name} is hidden',
  'labels.is_back': '{name} is in the list again',
  'labels.more_about': 'More about {name}',
  'labels.none_hidden': 'No label is hidden.',
  'labels.not_saved': 'This did not work. Try again.',
  'labels.show_again': 'Show again',
  // the same button for a screen reader: it begins with the words that are seen
  'labels.show_again_name': 'Show again: {name}',
  // spoken only: the button "Remove" beside a line
  'common.remove_name': 'Remove {name}',
  'common.rename': 'Rename',
  'common.delete': 'Delete',
  'common.name': 'Name',
  // a button with three dots
  'common.more': 'More',
  'common.nothing_matches': 'Nothing matches.',
  'count.episodes': { one: '{n} episode', other: '{n} episodes' },
  // buttons that start music, or put it in the queue: to do it
  'queue.play': 'Play',
  'queue.shuffle': 'Shuffle',
  'queue.shuffle_about': 'Play it in a random order',
  'queue.play_next': 'Play next',
  'queue.add': 'Add to queue',
  'queue.add_about': 'Add to the end of the queue',
  'queue.play_from': 'Play from here',
  'album.go_to': 'Go to the album',

  // ── playlists (static/js/playlists.js). {name} is the name that somebody gave a playlist ──
  'playlists.playlists': 'Playlists',
  // above the name on a playlist's own page
  'playlists.playlist': 'Playlist',
  'playlists.sort_changed': 'Recent',
  'playlists.sort_name': 'Name',
  'playlists.new': 'New playlist',
  'playlists.add_to': 'Add to a playlist',
  'playlists.no_tracks_yet': 'No tracks yet',
  'playlists.no_tracks': 'No tracks',
  'playlists.not_loaded': 'Could not load the playlists.',
  'playlists.none': 'No playlists yet',
  'playlists.none_about': 'Make one here, or add tracks and albums from their menus.',
  'playlists.gone': 'It is not there any more',
  'playlists.page_gone': 'This playlist is not there any more',
  // deleted ones, which can be brought back for 30 days
  'playlists.deleted': 'Deleted playlists',
  'playlists.deleted_about': 'They stay here for 30 days, then they are gone. Their tracks stay in your library.',
  'playlists.deleted_none': 'Nothing here.',
  'playlists.days_left': { one: '{n} day left', other: '{n} days left' },
  'playlists.bring_back': 'Bring back',
  'playlists.purge': 'Delete for good',
  'playlists.ask_purge': 'Delete {name} for good?',
  'playlists.ask_purge_about': 'It cannot be brought back.',
  'playlists.is_back': '{name} is back',
  'playlists.is_gone': '{name} is gone',
  'playlists.ask_delete': 'Delete {name}?',
  'playlists.ask_delete_about': 'You can bring it back for 30 days.',
  'playlists.is_deleted': '{name} is deleted',
  // its page. A line that cannot be played says why
  'playlists.empty': 'Nothing in it yet.',
  'playlists.empty_about': 'On any track or album, choose “Add to a playlist”.',
  'playlists.to_albums': 'Go to the albums',
  'playlists.episode_gone': 'Its podcast no longer has it',
  'playlists.podcasts_off': 'Podcasts are turned off',
  'playlists.not_followed': 'You no longer follow its podcast',
  'playlists.file_gone': 'Its file is gone',
  'playlists.lost': { one: '{n} track is no longer in the library. It is skipped.', other: '{n} tracks are no longer in the library. They are skipped.' },
  'playlists.lost_remove': { one: 'Remove it', other: 'Remove them' },
  // spoken only, at the handle to drag a line by
  'playlists.move_about': 'Move {title}',
  // spoken only, after it was moved: its place now
  'playlists.moved': '{title}: {n} of {total}',
  // short messages
  'playlists.removed': 'Removed {title}',
  'playlists.removed_tracks': { one: 'Removed {n} track', other: 'Removed {n} tracks' },
  'playlists.added': 'Added to {name}',
  'playlists.added_without': { one: 'Added to {name}, without {n} track no longer in the library', other: 'Added to {name}, without {n} tracks no longer in the library' },
  // tracks and episodes together
  'playlists.added_without_any': { one: 'Added to {name}, without {n} no longer there', other: 'Added to {name}, without {n} no longer there' },
  'playlists.saved_as': 'Saved as {name}',
  'playlists.saved_without': { one: 'Saved as {name}, without {n} track no longer in the library', other: 'Saved as {name}, without {n} tracks no longer in the library' },
  'playlists.saved_without_any': { one: 'Saved as {name}, without {n} no longer there', other: 'Saved as {name}, without {n} no longer there' },
  'playlists.not_all_again': 'Not all of it is saved yet: press Save again',
  'playlists.not_all': 'Not all of {name} is saved',
  // the window for a name
  'playlists.type_name': 'Type a name first.',
  'playlists.create': 'Create',
  'playlists.rename': 'Rename the playlist',
  'playlists.save_as': 'Save as a playlist',
  // {what}: "5 tracks, 2 episodes"
  'playlists.save_as_about': 'What plays and what comes next: {what}',
  // what the new playlist begins with: a track or an episode, or the tracks of an album
  'playlists.with': 'With {title}',
  'playlists.with_album': { one: 'With the {n} track of {title}', other: 'With the {n} tracks of {title}' },
  // a tick beside a playlist that has the track already
  'playlists.is_in': 'Is in it',

  // ── for all parts ──
  'common.add': 'Add',
  // {status}: a number of the web, such as 500
  'common.error_status': 'error {status}',
  'common.maybe_done': 'No answer from Wax Player. It may be done all the same: look at your library before you try again.',
  'common.no_album_matches': 'No album matches.',
  'count.discs': { one: '{n} disc', other: '{n} discs' },
  // the fields of an album
  'album.title': 'Title',
  'album.artist': 'Artist',
  'album.year': 'Year',
  'album.genres': 'Genres',
  'album.not_here': 'Not in the library right now',

  // ── sets: several albums, or discs, grouped into one album of many discs, or into one disc (static/js/albumsets.js, onedisc.js) ──
  // the window, and the buttons that open it. "Group" and "Ungroup": to do it
  'sets.group': 'Group discs',
  'sets.edit': 'Edit set',
  'sets.make_one': 'Make one disc',
  'sets.not_opened': 'Could not open the grouping step',
  'sets.old_server': 'This Wax Player cannot do that: reload the page',
  'sets.ungroup': 'Ungroup',
  'sets.back_to': { one: 'Back to {n} disc', other: 'Back to {n} discs' },
  // on the cover, which is spoken as 'sets.cover_choose' below: known to be wrong, as the word that is seen should be in it. Translate each as it is, and do not
  // copy the pair
  'sets.cover_change': 'Change',
  // spoken, and the other one shown when the pointer rests on the cover
  'sets.cover_choose': 'Choose the cover',
  'sets.cover_choose_about': 'Choose which disc\'s cover to show',
  'sets.cover_same': 'Every disc has the same cover. The album’s own page can look for another one.',
  'sets.title_of': 'Title of the set',
  // spoken only: what the two choices below are about
  'sets.how_shown': 'How they are shown',
  // two choices beside each other, long ones, and short ones for a phone
  'sets.each_a_disc': 'Each album is a disc',
  'sets.all_on_one': 'All on one disc',
  'sets.one_disc': 'One disc',
  // {order}: one of the five below
  'sets.order': 'Order: {order}',
  'sets.order_files': 'file names',
  'sets.order_discs': 'disc after disc',
  'sets.order_tags': 'track numbers',
  'sets.order_albums': 'as chosen',
  'sets.order_hand': 'by hand',
  // spoken only, at the handle of a line: {title} is a disc or a track
  'sets.move': 'Move {title}',
  // spoken only. {n}: "3", or "3-4"
  'sets.name_of': 'Name of disc {n}',
  'sets.take_out': 'Take out',
  'sets.take_out_name': 'Take {title} out',
  // where a track comes from
  'sets.disc_track': 'Disc {disc}, track {track}',
  // spoken only, at the field with a track's number
  'sets.number_of': 'Track number of {title}, {n} of {total}',
  // spoken only, after a track was moved
  'sets.moved': '{title} is now {n} of {total}',
  // the button that saves, on a wide screen and on a phone
  'sets.make_one_of': { one: 'Make one disc of {n} track', other: 'Make one disc of {n} tracks' },
  'sets.group_n': { one: 'Group {n} disc', other: 'Group {n} discs' },
  'sets.nothing_new': 'As it is now: nothing to save.',
  'sets.needs_two': 'Add another disc first.',
  'sets.needs_two_about': 'Add another disc to make a set.',
  'sets.hint_one': 'Drag a track, or type its number. Your music files are not changed.',
  'sets.hint_ungroup': 'You can ungroup at any time.',
  'sets.hint_files': 'Your music files are not changed.',
  'sets.perhaps': 'Perhaps also',
  'sets.search': 'Add a disc: search your albums',
  'sets.more_found': { one: '{n} more: type more words.', other: '{n} more: type more words.' },
  'sets.not_added': '“{title}” could not be added',
  // while it works, and what came of it
  'sets.saving': 'Saving…',
  'sets.grouping': 'Grouping…',
  'sets.ungrouping': 'Ungrouping…',
  'sets.slow': 'It takes longer than usual. You can close this, it goes on.',
  // {why}: the server's words
  'sets.not_changed': 'The set was not changed: {why}',
  'sets.saved': 'Set saved',
  'sets.grouped': 'Grouped into “{title}”',
  'sets.made_one': { one: 'Made one disc of {n} track', other: 'Made one disc of {n} tracks' },
  'sets.ungrouped': 'Ungrouped',
  'sets.discs_again': { one: '{n} disc again', other: '{n} discs again' },
  'sets.albums_again': { one: '{n} album again', other: '{n} albums again' },
  // a suggestion on an album's page, and its two answers
  'sets.another_disc': 'Another disc of “{title}”?',
  'sets.another_disc_about': 'It is in the same folder as the discs of that set.',
  'sets.disc_of_set': 'Disc {n} of a set of {total}?',
  'sets.disc_of_set_about': 'Its folder holds {n} discs, shown as {n} albums.',
  'sets.add_it': 'Add it',
  'sets.not_a_set': 'Not a set',
  'sets.not_again': 'It is not suggested again',
  // Settings > Tidy up
  'sets.to_group': 'Discs to group',
  'sets.to_group_about': 'Folders that look like one set of discs. Grouping changes no music file, and can be undone.',
  'sets.checking': 'Discs to group: checking…',
  'sets.not_checked': 'Discs to group: could not check.',
  'sets.likely': { one: '{n} likely set of discs shown as separate albums', other: '{n} likely sets of discs shown as separate albums' },
  'sets.none': 'No discs to group.',
  'sets.none_left': 'Nothing left to group.',
  'sets.to_add': { one: '{n} disc to add to this set', other: '{n} discs to add to this set' },
  'sets.review': 'Review…',
  // covers selected in the library: a button, and the line beside it
  'sets.group_short': 'Group',
  'sets.selected': { one: '{n} selected', other: '{n} selected' },
  'sets.tap_covers': 'Tap the covers to group',
  'sets.select_two': 'Select two albums or more.',

  // ── the first start: where the music is, the device, online or not (static/js/setup.js) ──
  // the button that leads to the next step
  'setup.next': 'Next',
  'setup.skip': 'Skip for now',
  'setup.start': 'Start listening',
  'setup.folder_first': 'Add the folder of your music first.',
  'setup.folder': 'Where is your music?',
  'setup.folder_about': 'Choose the folder that holds your FLAC, MP3, WAV, AIFF and AAC (.m4a) files. Wax Player only reads it: nothing is moved, renamed or retagged. You can add more folders later in Settings.',
  'setup.folder_use': 'Use this folder',
  // {example}: a part of a command
  'setup.folder_docker': 'In Docker, the music must be mounted into the container first (e.g. {example}).',
  'setup.folder_hint': 'Add a folder to continue',
  'setup.folder_closed': 'Cannot open this folder',
  'setup.no_folders': 'No sub-folders.',
  'setup.folder_added': 'Folder added, scanning it now',
  'setup.folder_not_added': 'Could not add this folder',
  'setup.device': 'Where do you listen?',
  'setup.device_about': 'Wax Player plays on UPnP / DLNA players on your network: streamers, amplifiers, AV receivers, some speakers and TVs. The music goes straight from Wax Player to the device, without transcoding.',
  'setup.searching': 'Searching your network…',
  // on the button, while it searches
  'setup.searching_short': 'Searching…',
  'setup.search_again': 'Search again',
  'setup.no_device': 'No device found yet. Check that it is on and on the same network as Wax Player.',
  // “This browser”: a line in the list of devices
  'setup.no_device_browser': 'Meanwhile you can listen in this browser: “This browser”, with the speaker button at the top.',
  'setup.device_hint': 'You can choose later with the speaker button',
  'setup.device_failed': 'Could not select this device',
  'setup.online': 'Album info and covers',
  'setup.online_about': 'Wax Player can complete your library with release dates, labels, album stories and missing covers.',
  // two choices, and what each does with one's data: say exactly the same
  'setup.online_yes': 'Look them up online',
  'setup.online_yes_about': 'Album titles and artists are sent to MusicBrainz, Wikipedia, Apple and Deezer. No account needed.',
  'setup.online_no': 'Stay offline',
  'setup.online_no_about': 'Only the tags and covers in your files are used. Nothing leaves your network, unless you set it up yourself.',
  'setup.online_locked': 'The project file of this server says so, with METADATA_ONLINE.',
  'setup.online_set': 'Set by the METADATA_ONLINE environment variable.',
  'setup.online_hint': 'Your library is scanned next',
  'setup.not_saved': 'Could not save the setup',
  'setup.scanning': 'Scanning your music',

  // ── the Now Playing screen and the bar at the foot (static/js/nowplaying.js, index.html) ──
  // the name of the screen, as a screen reader says it
  'player.now': 'Now playing',
  // the button that opens it
  'player.screen': 'Now playing screen',
  'common.close_esc': 'Close (Esc)',
  // spoken only: the place in the track, "1:23 of 4:05"
  'player.time_of': '{at} of {length}',
  'player.seek': 'Seek',
  'player.previous': 'Previous',
  'player.next': 'Next',
  'player.volume': 'Volume',
  'player.volume_about': 'Volume (drag, or scroll anywhere on this screen)',
  'player.quieter': 'Quieter',
  'player.louder': 'Louder',
  'player.shortcuts': 'Shortcuts',
  // in the place of a title: the device plays something that is not from here, and does not say what
  'player.another_source': 'Another source',
  // in the place of a title, with the line under it, while nothing plays
  'player.queued': { one: '{n} track queued', other: '{n} tracks queued' },
  'player.press_play': 'Press play to start',
  'player.nothing': 'Nothing playing',
  'player.choose_album': 'Choose an album in the library',
  // the cover turns over and shows them
  'player.details': 'The album\'s details',
  'player.show_details': 'Show the album\'s details',
  'player.about_episode': 'About this episode',
  'player.show_cover': 'Show the cover',
  // the two level meters with needles, as large as the cover
  'player.big_meters': 'Big meters',
  'player.level_left': 'Left level',
  'player.level_right': 'Right level',
  'player.meters_library': 'The meters follow the tracks of your library',
  // small words in a list of facts, so no capital: the volume is changed a little so that all albums sound as loud. {gain}: "+1.5"
  'player.levelling': 'levelling: measuring this album',
  'player.levelled_by': 'levelled {gain} dB',
  'player.levelled': 'levelled',
  'player.track_of': 'Track {number} of {total}',
  'player.disc_of': 'Disc {number} of {total}',
  // {name}: a disc's own title
  'player.disc_of_named': 'Disc {number} of {total}, {name}',
  'count.plays': { one: '{n} play', other: '{n} plays' },
  'device.this_browser': 'This browser',
  'device.choose': 'Choose a device',
  'device.choose_about': 'Choose the device to play on',

  // ── the lyrics on that screen (static/js/lyrics.js) ──
  'lyrics.lyrics': 'Lyrics',
  // the button that goes back to the line that is sung
  'lyrics.current': 'Current line',
  'lyrics.failed': 'The lyrics did not come. Trying again.',

  // ── the library while it loads and is scanned (static/js/init.js) ──
  // {error}: from the server, in English
  'library.scan_failed': 'Scan failed: {error}',
  'library.reads': 'Wax Player reads FLAC, MP3, WAV, AIFF and AAC (.m4a).',
  'library.nothing_in': 'Nothing found in {folder}',
  // in the place of the number of albums: the server does not answer
  'library.offline': 'Offline',
  'library.resyncing': 'Re-syncing the library',
  'library.no_scan': 'Could not start a scan',
  'library.not_loaded': 'Could not load the library',

  // ── correcting an album: the form "Edit album" (static/js/albumedit.js) ──
  'edit.edit_album': 'Edit album',
  'edit.files_stay': 'Your music files are not changed. Likes, tags and plays stay with the album.',
  'edit.cover_change': 'Change cover',
  'edit.cover_find': 'Find a cover',
  // in an empty field
  'edit.no_year': 'No year',
  'edit.no_genre': 'No genre: Folk, Chamber pop…',
  // small words before a value that can be chosen for a field: where it comes from. The other ones are "MusicBrainz", and the next
  'edit.files': 'Files',
  'edit.in_library': { one: 'In your library, {n} album', other: 'In your library, {n} albums' },
  // in the place of such a value: the files say nothing
  'edit.nothing': 'nothing',
  // a button at a field that says something else than the files
  'edit.undo': 'Edited · Undo',
  'edit.undo_about': 'Back to what your files say',
  // the same button, spoken. {field}: "Title", "Artist", "Year" or "Genres": a form that fits all four
  'edit.undo_field': '{field} is edited. Undo',
  'edit.twin': 'You have another album by this name, in {folder}. They stay two albums.',
  'edit.group': 'Two discs of one album? Group them',
  // {why}: a sentence, sometimes the server's in English
  'edit.not_saved': 'The album details were not saved: {why}',
  'edit.saved': 'Album details saved',
  'album.gone': 'This album is no longer in the library',

  // ── the titles of its tracks from online, opened from that form (static/js/albumtitles.js) ──
  'titles.find': 'Find the track titles online',
  'titles.from_online': { one: '{n} title is from online', other: '{n} titles are from online' },
  'titles.to_files': 'Back to the files’ titles',
  // an album came out in several editions: which one does somebody have
  'titles.which': 'Which one is yours?',
  'titles.looking': 'Looking online',
  'titles.busy': 'MusicBrainz is busy',
  'titles.busy_about': 'It often answers a moment later.',
  'titles.offline': 'No internet',
  'titles.turned_off': 'This server does not look anything up online',
  'titles.nothing': 'Nothing found',
  'titles.other_words': 'Search other words',
  'common.search': 'Search',
  // the years in which an edition came out: "1994 to 1999"
  'titles.years': '{from} to {to}',
  'titles.no_date': 'Date unknown',
  'count.editions': { one: '{n} edition', other: '{n} editions' },
  // at an edition: of how many tracks the length fits those that somebody has
  'titles.fit': { one: '{n} of {total} fit', other: '{n} of {total} fit' },
  // a table: the titles as they are, and the new ones beside them
  'titles.new': 'New titles',
  'titles.now': 'Now',
  'titles.in_files': 'In your files',
  'titles.online': 'Online',
  'titles.none': 'No title found',
  'titles.unlike': 'Length does not fit',
  // spoken only, at the box that takes a title or not. {number}: of the track, "3", or "2.3" on the second disc
  'titles.row': '{number}: {title}',
  'titles.row_unlike': '{number}: {title}, length does not fit',
  'titles.files_stay': 'Your music files stay as they are.',
  'titles.use': 'Use these titles',
  'titles.select_first': 'Select a title first.',
  'titles.changed': 'Track titles changed',
  'titles.files_back': 'The files’ titles are back',
  'titles.not_changed': 'The titles were not changed: {why}',

  // ── choosing a cover (static/js/covers.js) ──
  'covers.choose': 'Choose a cover',
  // headings: where the pictures below are from. The others are names: "MusicBrainz", "Apple"
  'covers.files': 'Your files',
  // where the cover of now is from. {name}: "MusicBrainz", "Apple"
  'covers.chosen_files': 'Chosen from your files',
  'covers.own': 'Your own picture',
  'covers.from': 'From {name}',
  'covers.use_own': 'Use my own picture',
  // spoken only, and the same field's words while it is empty
  'covers.search_label': 'Search covers with other words',
  'covers.search_hint': 'Search other words, e.g. Artist - Album',
  'covers.not_reachable': 'not reachable',
  'covers.not_now': 'Not available right now',
  'covers.none_in_files': 'No image in the album folder or the tracks',
  'covers.use': 'Use this cover',
  'covers.updated': 'Cover updated',
  'covers.not_used': 'Could not use this cover',
  'covers.kinds': 'Use a JPEG, PNG or WebP picture',
  'covers.too_big': 'The picture is too big: 15 MB at most',
  'covers.own_not_used': 'Could not use this picture',
  // a button, and what is said once it is done
  'covers.to_files': 'Back to the cover from your files',
  'covers.removed': 'Cover removed',
  'covers.not_reset': 'Could not reset the cover',

  // ── Settings > Services: Discogs (static/js/discogs.js). A token is a long password that somebody makes there for this server ──
  // "Change cover": the words of 'edit.cover_change'
  'discogs.about': 'With a token from your Discogs account, Change cover also offers Discogs covers, and albums MusicBrainz has no Discogs link for are looked up by artist and title.',
  'discogs.not_loaded': 'Could not load the Discogs settings.',
  'discogs.home_only': 'You can do this only on your local network.',
  'discogs.home_only_token': 'The token can only be changed from your local network.',
  'discogs.looking': 'Looking for missing links: {done} of {total} albums, {found} found',
  // {albums}: "12 albums"
  'discogs.last_search': { one: 'Last search: {n} link found for {albums}', other: 'Last search: {n} links found for {albums}' },
  // the small line under "Services" in the list of settings
  'discogs.sum_none': 'Discogs: no token',
  'discogs.sum_connected': 'Discogs: connected',
  'discogs.sum_as': 'Discogs: connected as {name}',
  // a small red mark in that list
  'discogs.badge_error': 'error',
  'discogs.none': 'No token yet',
  'discogs.connected': 'Connected',
  'discogs.connected_as': 'Connected as {name}',
  'discogs.change': 'Change token',
  'discogs.offline': 'Online lookups are off for this server: Discogs is not asked anything.',
  // {address}: of a page of Discogs
  'discogs.make': 'Make a personal access token on {address} (free, with a Discogs account) and paste it here. It stays on this server, and is never shown again or put in a backup.',
  'discogs.token': 'Personal access token',
  'discogs.token_label': 'Discogs personal access token',
  'discogs.checking': 'Checking…',
  'discogs.is_connected': 'Discogs connected',
  'discogs.ask_remove': 'Remove the Discogs token? The links found so far and the covers you chose stay.',
  'discogs.is_removed': 'Discogs token removed',
  'discogs.this_album': 'This album on Discogs',
});

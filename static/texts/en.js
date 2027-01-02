// The page's texts in English, the language that the others are made from. Keys by the part of the page; how they are used: static/js/texts.js.
// A text is a whole sentence. The exceptions are {when} of the sleep timer and {weekdays} and {slot} of the
// statistics, pieces that French and Spanish can put there as they are: do not copy them.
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
});

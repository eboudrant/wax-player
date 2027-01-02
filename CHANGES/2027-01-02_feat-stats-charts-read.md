# The charts of Stats, without a mouse

## Intent
The numbers of the two charts, time heard over time and by weekday and hour, were only in the bubble of a mouse or a tap. And the chosen period and step were marked by color only.

Prompts summary: two accessibility corrections in Stats; nothing looks different.

## Changes
- Each chart has its numbers as a table for a screen reader.
- Each chart is one Tab stop: the arrows go from mark to mark and show the same bubble, Home and End go to the ends, Escape closes the bubble.
- The chosen period and step say that they are pressed. After another step is chosen the keyboard stays on it.

## Verification
- `tests/screenshots/stats-charts.spec.js`, on a phone and a desktop. The screenshots of Stats are the same.

## Files modified
- `static/js/stats.js`, `static/texts/en.js`, `static/styles.css`, `tests/screenshots/stats-charts.spec.js`

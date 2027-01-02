# Hidden record labels, and an order of one's own

## Intent
A record label that nobody wants to see leaves the list of labels. Each profile can have its tags and the tabs of the library in an order of its own. Here the server's part, in the Kotlin server only; the web app shows nothing of it yet.

Prompts summary: an option to disregard a label, and a way back in the settings; tags and tabs in an order saved with the profile.

## Design
- A hidden label is hidden for everybody at home, as tags are everybody's. Its albums stay, and new ones do not bring it back.
- The order is kept with the profile, as its theme is, so it is in the backup. The server answers the whole list, with what came since at its place.
- Two words in `/api/hello`: `hidden_labels` and `order`.

## Changes
- `labels.kt`: `u.hidden_labels`, `/api/labels/hidden`. `orders.kt`: `/api/order`.
- `server-kotlin/shared/`: `hidden_labels.md`, `order.md`, `cases/order.json`.

## Verification
- `test_labels.kt`, `test_orders.kt`, `test_admins.kt`, `test_outside.kt`: GitHub's check.

## Files modified
- `server-kotlin/server/src/main/kotlin/server/`: `labels.kt`, `orders.kt`, `profiles.kt`, `news.kt`, `admins.kt`, `door.kt`, `handler.kt`, `hello.kt`
- `server-kotlin/build.gradle.kts`, `server-kotlin/tools/new.txt`, `server-kotlin/shared/`, and the tests

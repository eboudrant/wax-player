# Why a device is not let in any more

Only in the Kotlin server, at the port for outside, for a device that shows its key (`X-Wax-Key`). No word in `/api/hello`: `reason` stands beside the answer as it always was, and a client that does not know it shows what it shows today.

| Status, `why` | `reason` | What happened | The way out |
|---|---|---|---|
| 401 `signed_out` | `invite_again` | It was let in with a code, and that profile is gone | a new invitation; this key is not good again |
| 503 `trouble` | `profile_gone` | Its person is on the list, but their profile is gone | an admin chooses another profile for them; **the key stays, and is good again then** |
| as before | not there | anything else | as before |

- The header `X-Wax-Why` has `why`, as before.
- Only a key that the server knows, and that was used in the last 90 days, is told a reason. Any other gets the answer of a stranger.
- **With `profile_gone` the client keeps its key**, also though it is not let in. A client that took any `reason` for "signed out" would throw away a key that is good again a minute later: worth a test of its own in each.
- Nothing has to be asked by the clock: "Try again" is a button.

```json
{"error": "this server cannot tell right now: try again", "why": "trouble", "reason": "profile_gone"}
```

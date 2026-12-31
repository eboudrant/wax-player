# How the queues work

The queue is the list of tracks that play one after another. As a rule every device has a queue of its own, and your page shows the queue of the device
that is chosen in it. One of the settings below changes that.

Two kinds of devices can play:

- **A device at home**: a streamer, a speaker, a receiver. Everybody at home sees it.
- **A phone, tablet or browser** that plays by itself. **Only that phone, tablet or browser sees it**: nobody else can choose it or start music on it. This is so with every setting below.

## The setting

**Settings > Devices > Queue** has three choices. A new installation begins with **A queue per device**.

### A queue per device

Everybody chooses a device in their own page. Two people who choose the same device share its queue. Two people on two devices do not disturb each other.

```mermaid
flowchart LR
  A["Your page"] --> L["Living room<br>its own queue"]
  B["Somebody else's page"] --> L
  C["A third page"] --> K["Kitchen<br>its own queue"]
  P["A phone that plays by itself"] --> Q["The phone<br>its own queue"]
```

### Automatic

The same as above, with one thing more: a page that you open shows a device at home that plays now. It only shows it. Nothing starts, stops or moves.
A phone, tablet or browser that plays music itself, or did in the last 15 minutes, stays where it was.

```mermaid
flowchart TD
  A["A page is opened"] --> Q{"Does it play music itself,<br>or did it just now?"}
  Q -- yes --> S["It stays where it was"]
  Q -- no --> H{"Does a device at home play?"}
  H -- yes --> L["It shows a device that plays,<br>its own one if that plays"]
  H -- no --> W["It stays where it was"]
```

### One queue for every device

There is one queue at home and one device that plays it. Whoever chooses another device at home moves the queue there, for everybody.
Who plays on their own phone has a queue of their own there, and the one at home stays as it is.

```mermaid
flowchart LR
  A["Your page"] --> O["The queue of the home"]
  B["Somebody else's page"] --> O
  O --> L["The device chosen last<br>Living room"]
  P["A phone that plays by itself"] --> Q["The phone<br>its own queue"]
```

## Choosing another device while music plays

The music goes along: the first device goes quiet, and the new one plays on at the same place. The queue takes the place of the one that device had. Music that is paused stays where it is. If the new device plays already, it keeps its own music and nothing is moved:
your page then shows that device. The one before plays on too. To pause it, choose it again.

```mermaid
flowchart TD
  C["You choose another device"] --> M{"Did music play<br>on the one before?"}
  M -- no --> N["Your page shows the new device<br>and its queue"]
  M -- yes --> B{"Does the new device<br>play already?"}
  B -- yes --> N
  B -- no --> G["The queue goes along<br>and plays on there"]
```

With **One queue for every device** there are two differences:

- Between devices at home the whole queue always moves, playing or paused. What the new device plays is replaced.
- When you choose your own phone, tablet or browser, nothing goes along: the queue of the home stays where it is, for the others. When you go back to a device at home, music that plays
  on your phone goes along and becomes the queue of the home. If the queue of the home plays, or that device plays already, your phone pauses and keeps its queue, and the queue of the home goes to
  the device you choose.

## Where a track lands

| You press | What happens |
|---|---|
| **Play now**, or Play on an album | The queue is replaced, and the music starts |
| **Play next** | It comes right after the track that plays now |
| **Add to queue** | It comes at the end |

During [a jam](jam.md) everybody's songs take turns, and yours keep their order among themselves.

```mermaid
flowchart TD
  Before["<b>Before</b><br>1. Track 1, plays now<br>2. Track 2"]
  Next["<b>Play next</b> with Track X<br>1. Track 1, plays now<br>2. Track X<br>3. Track 2"]
  End["<b>Add to queue</b> with Track Y<br>1. Track 1, plays now<br>2. Track X<br>3. Track 2<br>4. Track Y"]
  Before --> Next --> End
```

## Whose listening it is

With more than one profile (**Settings > Profiles**), a track counts in the history of the person who put it in the queue, whoever presses Pause or changes the volume. When two people add to one queue,
each keeps their own tracks. Two things change that:

- **The music is over.** Who presses Play on a queue that ended, was stopped, or has been paused for more than half an hour takes it over from that track on.
  So it is when the device went to sleep, or played something else meanwhile.
- **Somebody picks another track** in a queue that one person made. From that track on it counts for who picked it.

## After a restart, and after time away

- **The server starts again:** every queue is kept, with its place, and with who added what. No device at home begins to play because of it.
- **A device at home that played on meanwhile** plays on, and the page finds its place again.
- **A phone, tablet or browser that played on meanwhile** goes on in its track.
- **One that fell silent because it could not reach the server** goes on by itself when that lasted ten minutes at most. After that, its queue is still there and waits for Play.
- **What was paused** stays paused.

## For who reads the code

| File | What it does |
|---|---|
| [`server/player.py`](../server/player.py) | A `Player` for each device: its queue, the place in it, the next track. `zone_for` finds the player of a request, `choose` moves the music |
| [`server/renderers.py`](../server/renderers.py) | The devices that were found, and the list that a page may see (`status`) |
| [`server/browser.py`](../server/browser.py) | A phone, tablet or browser as a device: it asks every second or two what to play, and says where it is |
| [`server/handler.py`](../server/handler.py) | The requests |
| [`static/js/player.js`](../static/js/player.js) | The bar, the list of devices and the queue in the page |
| [`static/js/rooms.js`](../static/js/rooms.js) | Automatic: which device an opened page shows |
| `data/queues/` | A file for each queue |

A request says who asks (`X-Wax-Client`) and which device that page shows (`X-Wax-Zone`). The answer names the device it is about (`zone`), and the page keeps to that one.

```mermaid
sequenceDiagram
  participant Page
  participant Handler as handler.py
  participant Player as player.py
  participant Device
  Page->>Handler: POST /api/player/play (X-Wax-Client, X-Wax-Zone)
  Handler->>Player: zone_for(client, zone)
  Note over Player: The page's own browser: its own player.<br>One queue for all: the player of the home.<br>Else the device that the page shows.
  Player->>Device: play this track, then this one
  Player-->>Handler: state, with "zone"
  Handler-->>Page: the answer, and the page keeps the zone
  loop while it plays
    Player->>Device: where are you?
    Page->>Handler: GET /api/player
    Handler-->>Page: track, position, zone
  end
```

The rules are tests that every client can run: [`own-device.json`](../shared/cases/own-device.json) (who sees and plays on which device) and [`queue.json`](../shared/cases/queue.json)
(what the buttons do to a queue). The server's own are in [`tests/test_zones.py`](../tests/test_zones.py), [`tests/test_own_device.py`](../tests/test_own_device.py),
[`tests/test_goes_on.py`](../tests/test_goes_on.py) and [`tests/test_profiles.py`](../tests/test_profiles.py).

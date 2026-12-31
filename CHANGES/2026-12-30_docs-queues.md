# A guide: how the queues work

## Intent
Prompts summary: "could you add a doc in the repo with diagrams? explaining how the queueing works".

## Design
- For somebody who uses Wax Player first, then a short part for who reads the code.
- The diagrams are Mermaid, which GitHub draws by itself.

## Changes
- `docs/queues.md`: the three settings, choosing another device, where a track lands, whose listening it is, what survives a restart, and how a request finds its player.
- Links from the README, the list of the guides and "Using Wax Player".

## Verification
- Each statement was compared with the code or a test. The diagrams were looked at on GitHub.

## Files modified
- `docs/queues.md`, `docs/README.md`, `docs/using.md`, `README.md`

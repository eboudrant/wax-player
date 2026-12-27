# A device can tell at home that this is its server

## Intent
A device that came in outside, with a key of its own, meets a server at home that says it is the same one. Before it uses that, it can ask for a proof.
**Prompts summary:** a check value from what both share already, only with Python's own library; the server answers only for the address it was really asked at.

## Design
- `POST /api/outside/prove` `{"device", "random", "at"}` at the port for home: `{"proof"}`, an HMAC-SHA256 over the question, the address and the server's lasting name.
- Both have the device's key, so no new secret goes anywhere. The server sees that key only outside, by https; then it keeps a value made of it (`shared`), not the key.
  It is not the hash of the key that the file has already: that one goes over plain http when an invitation is taken at home.
- `at` has to be the address and port where the connection arrived, as the system says (`getsockname`), and one of a home. So somebody in the Wi-Fi who passes the question on gets
  no answer. Nor is there one behind Docker's bridge or a proxy: the device then knows no more than before.
- Every "no" is the same, 404 `no_proof`. At most 10 questions a minute for each address.
- Its limit: who takes over the server's own address and port, and can reach the server too, can pass the question on and gets an answer. Plain http can still be read and changed by
  somebody in between. Both are as before.

## Changes
- `server/invitation.py`: `shared`, `prove`; `used` notes `shared` once for a device that came in with a version before. `server/handler.py`, `server/admins.py`, `server/door.py`.
- `server/hello.py`: `proves`. `shared/README.md`, `shared/cases/invitation.json` (`proof`): for whoever writes a client.
- `data/devices.json` gets one value more for each device. 26.25.0 and before keep it and do not read it. The file is in no backup, as before.

## Verification
- `tests/test_invitation.py` (`ProofTest`): the shared cases, everything that gets no answer, who was never outside, who came in with a version before, too many questions, and over
  the wire with the address that the system says.

## Files modified
- `server/invitation.py`, `server/handler.py`, `server/admins.py`, `server/door.py`, `server/hello.py`, `shared/README.md`, `shared/cases/invitation.json`, `demo/fake-api.js`,
  `tests/test_invitation.py`, `tests/test_admins.py`

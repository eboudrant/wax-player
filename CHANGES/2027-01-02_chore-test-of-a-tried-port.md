# A test looked at a port in the moment of a try

## Intent
`test_one_that_stops_at_once_each_time_is_tried_less_and_less` wants the port shut after 2.5 seconds. The server tries it again now and then, and each
try has it open for a moment: on a busy machine the test could look just then.

## Design
It waits until the port is shut. The server says once that the port stopped, and once more only when it was seen open in between: that is what the test wants now.

## Changes
One test. The server is the same.

## Verification
With each try open for 0.3 seconds, the test failed before and passes now.

## Files modified
- `tests/test_outside_switch.py`

# Certified devices

wax-player is made on two players. People who own others can test them, and a model whose reports were read is marked "Certified for wax-player".

## What it means
People who own this model ran the device test, and the owner of this repository read their reports. It is not proof, since a report can be
made up, and it does not come from the maker.

## The test
Settings > Devices > Test this device: about 4 minutes, soft beeps, at home only (`server/devicetest.py`).

- **All good**: FLAC, MP3, WAV, pause, seek, the next track and stop work, and nothing the device says it does fails.
- **Works, with limits**: it plays, and some of these do not work.
- **Problems**: no FLAC or no MP3, or it does not stop.

A gap between tracks, no volume or no standby is written down. It is not a failure.

A volume that is off is one person's setting, not the model: the list then says that it can be turned on or off, and it counts as neither good nor
bad.

One check can be done again on its own, until wax-player or the device's software is updated.

## The report
wax-player sends nothing. It shows the report, then opens GitHub's form filled in with it, and the person sends it there, under their GitHub name.

In it (`server/devicereport.py`, `FIELDS`): maker, model, model number, firmware, the versions of wax-player and of the test, each step's
result, the formats the device says it plays, how precise its position is. Never the device's own name, an address, an id, a serial number, or
anything of the library.

## On GitHub
[wax-player-certified](https://github.com/eboudrant/wax-player-certified) holds the reports, apart from the app. People open issues, and its files are
the database:

- `devices/<maker>/<model>.json`: a file for each model, with its reports. A person counts once, with their last report.
- `devices.json` and the README's table: every model, made from those files.

Its own files (the form, the workflow, the README) are in `tools/certified-repo/` here, tested with the rest: change them here, then copy them
there. Its workflow runs `tools/device_reports.py` of this repository's `main`:

1. A report comes in. It is checked: known fields and known values, plain words, a size limit. A comment says what it holds, or what is wrong.
   Nothing else of the issue is used or repeated. What is filed later is that comment, so an edit of the issue afterwards changes nothing.
2. The owner puts a label on the issue: `certified`, `limits` for a model that works with limits, or `rejected`.
3. The model's file and the lists are written, in one commit that names the issue, and the issue is closed.

To change a decision or withdraw one: reopen the issue and change its label (`rejected` takes the report out). A file can be changed by hand
too: the lists are made again.

One model is the maker and the model name, without case, accents or signs. Firmware is in each report, not in the name. When several products
share a name, add its key to `SPLIT` in `server/devicereport.py`: the model number then counts too.

## In a release
One good report is enough: the app says how many people sent one. At each release Claude runs `python3 tools/device_list.py` in the version's
pull request: it copies `devices.json` to `server/devices.json`, and the owner sees the change there. The list comes with the version, signed with
the rest. wax-player never downloads it apart.

## In the app
- The device picker: a small mark after the model. For the device in use, one line offers the test when its model is not certified. A tap
  closes it for good.
- Settings > Devices, inside the device: how many people, which firmware, what does not work, and the reports on GitHub.
- New firmware does not take the mark away: the page says which one was tested.
- The list only says what to expect. What a device can do is asked of the device (`server/capabilities.py`).

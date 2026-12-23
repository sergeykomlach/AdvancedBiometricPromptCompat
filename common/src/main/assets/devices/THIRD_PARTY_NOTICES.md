# Device catalogue provenance

## Google Play device models

`by_model.json` is a byte-for-byte copy of the [AndroidTrackers snapshot](https://github.com/androidtrackers/certified-android-devices/blob/03db076e1ed8c3985eb5278d9107d2cb7743b0c2/by_model.json)
at revision `03db076e1ed8c3985eb5278d9107d2cb7743b0c2`. Its SHA-256 is
`a246a6cfc57ba008b25a118caf1ff18f9ca48ab4fc92241281b675f0c181be50`.
The [corresponding generator](https://github.com/androidtrackers/certified-android-devices/blob/03db076e1ed8c3985eb5278d9107d2cb7743b0c2/sync.py)
transforms the [Google Play supported devices CSV](https://storage.googleapis.com/play_public/supported_devices.csv)
into this JSON index. [ANDROIDTRACKERS-MIT.txt](ANDROIDTRACKERS-MIT.txt) preserves
the AndroidTrackers license. Redistribution terms for the underlying Google Play
data require their own verification.

## Android ROM devices

`devices.json` is a byte-for-byte copy of the [NowROM snapshot](https://github.com/nowrom/devices/blob/3c2aad81d684ca5d24eb7096fdcd5820064123e5/devices.json)
at revision `3c2aad81d684ca5d24eb7096fdcd5820064123e5`. Its SHA-256 is
`41a201eb51a65ffcdefaf5c73ed4263eeba929c964a501a571acd5436f4233146`.
The [upstream source and generation tools](https://github.com/nowrom/devices/tree/3c2aad81d684ca5d24eb7096fdcd5820064123e5)
include the [list of ROM sources](https://github.com/nowrom/devices/blob/3c2aad81d684ca5d24eb7096fdcd5820064123e5/README.md).
[NOWROM-GPL-3.0.txt](NOWROM-GPL-3.0.txt) preserves the upstream project license.
The underlying ROM catalogue entries come from multiple projects.

## GSMArena device specifications

`specifications.json` was generated from device and review data on
[GSMArena](https://www.gsmarena.com/). Individual source URLs are recorded in each
record's `_metadata.spec_url` and `_metadata.review_url`. This snapshot includes
GSMArena's test results as well as device specifications. Selected OS, price
and availability fields incorporate the November 21–22, 2026
[Ni7chal14 snapshot](https://github.com/Ni7chal14/gsmarena-smartphone-analysis/blob/9723f1b06da3678f20d7763d4a088ad7165e015e/data/gsmarena_phones_raw.csv).
The Galaxy S21 5G price uses the November 18, 2026
[shishir1321x snapshot](https://github.com/shishir1321x/samsung-phone-assistant/blob/90460efa495e355d66374dd6f416ee91067f1baa/data/phones.json).
The 3,762 supplementary device records contain names, sensor descriptions and
model codes from the [kalani23 workbook](https://github.com/kalani23/gsm_arena/blob/5f1d078501ffabccff7730aa52d9c0b7b3a723a6/gsmarena_devices.xlsx).
Their `_metadata.spec_source` is `device_only`. Both URLs point to the device
page, and `scraped_at` records the source observation time in UTC.
The SHA-256 of `specifications.json` is
`92811316b5b9b279aaf4077d2f7cfbf9122678fd1e8a54df3a0cde8e75f17b2e`.
The [GSMArena terms of use](https://www.gsmarena.com/terms.php3) limit document
copying to personal, informational, non-commercial use and require prior written
permission for wider distribution. The project owner confirmed permission to
distribute this snapshot via Maven Central in 2.4.rc-56.

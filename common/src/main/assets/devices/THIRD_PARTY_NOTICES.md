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
GSMArena's test results as well as device specifications. Its SHA-256 is
`46528b9380677b196ce40b7a9097579e136210522cfd7fc062d3010141085746`.
The [GSMArena terms of use](https://www.gsmarena.com/terms.php3) limit document
copying to personal, informational, non-commercial use and require prior written
permission for wider distribution. A redistribution grant for this compilation
has yet to be recorded in the project.

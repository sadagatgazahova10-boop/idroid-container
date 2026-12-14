# Machbox KioskHost (`idroid-kioskhost`)

Clean-room single-app container supervisor (`dev.machbox.kioskhost`, GPL-3.0-or-later) replacing `SpringBoard` under `fwprep job -profile container`.
Reads `/private/var/mobile/Library/Machbox/target.env`, prepares isolated sandbox directories, exports Mali-G57/PanVK safe CoreAnimation flags, and supervises the target `.ipa` executable directly.

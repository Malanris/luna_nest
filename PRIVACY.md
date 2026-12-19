# Luna Nest privacy · 0.1.10

Loyalty cards, photos and labels are stored in the app's private storage on this
device. This version has no account, server sync, advertising, analytics or crash
reporting. The app sandbox is not app-level database encryption or E2EE.
Shopping lists, calendar events and tasks are stored separately on the device and are not included in card ZIP exports. The local calendar does not read or write the Android system calendar.
Family member names and task assignments are also stored on this device. Local profile switching does not authenticate users or isolate them from someone with access to this device; it is not sharing across devices.
Android backup is disabled; Luna Nest also excludes app data from Android
backup and device-transfer rules. Use the explicit export action to back up cards.

- Camera access scans barcodes. You can enter barcodes without it.
- Bluetooth is used to copy cards to the paired Wear OS companion if enabled.
- NFC can be paused while displaying a card to avoid an accidental payment prompt.
- Notifications may be used by the Wear OS sync service and for optional local event reminders. Event titles are visible in unlocked notifications; lock-screen previews use a generic title where supported by device settings. Notes and locations are not included. Reminders use Android alarm access if granted and are restored after reboot.
- Android 6 may ask for storage access for import or export.

Catima-compatible exports and share links are deliberate disclosures. A link can
contain the actual card data. Keep exports private, use a strong password when
needed, and only share links with intended recipients. Websites opened from app
links are subject to those sites' privacy policies.

Source and issue reporting: https://github.com/Malanris/luna_nest.
Do not include real loyalty card details or export files in issue reports.

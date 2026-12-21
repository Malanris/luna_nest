# Luna Nest

Luna Nest is an independent GPL-3.0-or-later fork of Catima. Cards, shopping,
plans and personal tasks work offline without an account. Card ZIP export does
not include other modules.

## Experimental family sync (0.2.0-e7)

The first cross-device workflow is **shared family tasks**. The app can
connect to a self-hosted HTTPS server under **Settings → Account & family**.
Create a family and use **Invite by QR**. The recipient signs in to their own
account on the same server and scans the one-use invitation in **Account & family**.
Creating QR invitations requires the e7 server API.
The inviter and recipient must keep the private invitation code out of public
chats and logs. Existing local records are never uploaded automatically. Luna Cloud and payments
are disabled placeholders.

In **Shared family tasks**, choose **From device** to preview and copy a task
you created in the primary local profile. Choose the online assignee explicitly.
On a synced task you created or were assigned, **Copy to device** saves a local copy. The original
stays where it is; copies do not continue to sync to each other. When signed in,
the primary local profile is fixed. To change it without changing task owners,
sign out, select your local profile in **Tasks → Profile**, and choose **Make
this profile primary**. The existing tasks API remains unchanged.

Cards, Shopping and Plans open the family collection once signed in. Choose a
family and confirm **Sync all from this device** once; there is no per-item
sharing setting. The app preserves offline originals and queues edits made
without a connection while signed in. Synchronization runs while a shared
section is open; this preview does not use push. Loyalty photos, changing codes
and local calendar reminders are not uploaded. The new family sections require
the e3 server; existing tasks keep the same API.

See [self-host installation](server/README.md) and [security boundaries](docs/luna-nest/family-security.md).

## Move cards from Catima

1. In Catima, use **Import/Export** to export your cards into a ZIP.
2. Install the Luna Nest phone APK alongside Catima. Open **Cards**, then
   **Import/Export** and choose the ZIP.
3. Verify groups, card details and images before deleting anything in Catima.
   Use the separate companion APK only on a Wear OS watch.

Скидочные карты работают офлайн. Чтобы перенести данные, экспортируйте ZIP
из Catima, затем откройте **Карты → Импорт/экспорт** в Luna Nest.

[Changelog](LUNA-NEST-CHANGELOG.md) · [Build and test](docs/luna-nest/release.md) ·
[Privacy](PRIVACY.md) · [Attribution](NOTICE-LUNA-NEST.md) ·
[Documentation](docs/README.md) · [GPL license](LICENSE)

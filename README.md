# Luna Nest

Luna Nest is an independent GPL-3.0-or-later fork of Catima. Cards, shopping,
plans and personal tasks work offline without an account. Card ZIP export does
not include other modules.

## Experimental family sync (0.2.0-e1)

The first cross-device workflow is **shared family tasks**. The app can
connect to a self-hosted HTTPS server under **Settings → Account & family**.
Create a family, invite a verified email, and open **Shared family tasks**.
The inviter and recipient must keep the private invitation code out of public
chats and logs. Existing local profiles and records are not uploaded or
modified. Luna Cloud and payments are disabled placeholders.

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

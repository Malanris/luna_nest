# Luna Nest attribution and changes

Luna Nest is an independent modification of [Catima](https://github.com/CatimaLoyalty/Android),
by Sylvia van Os and contributors, based on Loyalty Card Keychain by Branden Archer.
The upstream LICENSE and copyright notices are retained. The combined source is
distributed under GPL-3.0-or-later; individual dependencies retain their licenses.

Changes in 0.1.0: standalone Android app identity, dashboard and navigation,
English/Russian Luna branding, opt-out of Android backup and removal of the
upstream crash-reporting route. The card storage and import/export formats are
based on Catima. The original Git history, author and translator attribution,
and third-party notice sources in About are preserved.

See the Gradle version catalog for exact direct dependency versions, the Gradle
runtime dependency reports for transitive versions, and the upstream About view
for the original library credits.

## Merchant logo catalogue assets (0.2.8)
The independently licensed public catalogue images, exact source URLs and
attribution are recorded in `server/logo-assets/manifest.json`. Brand names
and trademarks are used for identification only, not endorsement. The
original generic Luna Nest badge for Pyaterochka is CC0-1.0, not an official
logo. Self-host operators may supply their own separately designated image;
operator-provided files are not included in the repository's public asset set
and their copyright license is explicitly unverified.

## TinyASR offline voice input (0.2.18)
[TelegramMessenger/TinyASR](https://huggingface.co/TelegramMessenger/TinyASR)
and [tinyasr](https://github.com/dkaraush/tinyasr), revision
`8bdecc4d2bdd3eb53f3c7961372f8b102ea86dd0`, GPL-3.0-or-later with its
app-store additional permission. The EN/RU/UK INT4 and Silero VAD packs are
bundled unmodified. License texts are included alongside the weights.
Corresponding source, including upstream engine, checkpoints and training
recipes, is available from the linked projects; the JNI bridge and pinned
reproducible build are in `tools/voice/`. No cloud speech provider is used.

# Curated merchant icon source assets

These public image assets are separate from Luna Nest's GPL application code.
Each normalized RGBA PNG is recorded in manifest.json, with exact Wikimedia
Commons source page, copyright license, attribution, SHA-256, byte length and
merchant aliases. PD-textlogo denotes a public-domain simple logo according
to the source file page; trademark rights may still apply. The marks are
used only to identify the corresponding merchant, not to suggest affiliation
or endorsement. Rasterization/resizing is identified in each attribution.
Original generic badges are released under CC0-1.0 and explicitly marked
as non-official; they are not copies of a merchant's current logo.

- Copyright source policy: https://commons.wikimedia.org/wiki/Commons:Licensing
- PD-textlogo explanation: https://commons.wikimedia.org/wiki/Template:PD-textlogo
- CC0 text: https://creativecommons.org/publicdomain/zero/1.0/

The logo catalogue is built offline after manual review, never by trusting
a user-uploaded file or fetching from a client-supplied URL.

```bash
cd server
python3 brand_logo_prepare.py --input logo-assets --output brand_logo_catalog_data.py
```

The generated module is the only copy of the image bytes used in the signed
API update. The original source filenames, transformed images and manifest
remain available in this directory for review and reproducibility. No card
photos or personal information are present.

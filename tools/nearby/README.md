# Luna Nest regional offline place packs / офлайн-справочники магазинов

These optional tools build **regional** packs from open geographic data for
nearby loyalty-card selection. They do not use a card number, QR payload,
account, purchase history or user's personal location. Choose an area yourself
and download a public dataset. The app can import the resulting
`*.jsonl.gz` file from its nearby/offline-pack settings.

## Как пользоваться

1. Скачай нужный открытый набор геоданных; для Overture можно выбрать
   город прямоугольником, используя команду из раздела ниже.
2. Запусти генератор на ПК или сервере; **не нужно** устанавливать Python
   и хранить исходные гигабайты карт на телефоне.
3. Скопируй готовый архив `*.jsonl.gz` на телефон и импортируй в Luna Nest
   в разделе офлайн-справочников рядом с настройкой «Карты рядом».
4. Для обновления скачай свежую дату исходных данных, снова запусти
   генератор и импортируй новый файл того же региона и источника.

Справочники нужны только для поиска ближайшего филиала известной
торговой сети, их содержимое не привязывает карту к одному магазину.
Координаты открытых магазинов не являются координатами пользователя.
Результаты могут быть неполными: при наличии сети данные можно
дополнять онлайн-провайдерами.

## Quickstart (Python 3.11+)

From the repository root, use a throwaway virtual environment:

```bash
python3 -m venv .nearby-venv
source .nearby-venv/bin/activate
pip install -r tools/nearby/requirements-geofabrik.txt
pip install -r tools/nearby/requirements-overture.txt
python -m unittest discover -s tools/nearby -v
```

On Windows use PowerShell and `.nearby-venv\Scripts\Activate.ps1`,
or invoke the environment's `python.exe` directly.

### Geofabrik / OpenStreetMap

Download the smallest public OSM PBF region covering your area from
<https://download.geofabrik.de/>; do not download internal/history exports.
For Novosibirsk, the public [Siberian Federal District extract](https://download.geofabrik.de/russia/siberian-fed-district/)
contains the city and covers the example bounding box. Pick a specific
dated release; compare its MD5 file published alongside it before proceeding.
The PBF is a large regional file (hundreds of MiB), and conversion can
require several GiB of temporary disk and minutes of processing. Only
the resulting city pack is copied to your phone, not the original PBF.

Example, using the dated 2026-12-26 extract:

```bash
curl -fL 'https://download.geofabrik.de/russia/siberian-fed-district/siberian-fed-district-261226.osm.pbf' -o siberia.osm.pbf
curl -fL 'https://download.geofabrik.de/russia/siberian-fed-district/siberian-fed-district-261226.osm.pbf.md5' -o siberia.md5
# Compare the two printed digests (original names differ).
md5sum siberia.osm.pbf
cat siberia.md5
python tools/nearby/build_pack.py geofabrik \
  --input siberia.osm.pbf --bbox=82.65,54.80,83.24,55.18 \
  --region "Новосибирск и окрестности" --release 2026-12-26 \
  --source-url 'https://download.geofabrik.de/russia/siberian-fed-district/siberian-fed-district-261226.osm.pbf' \
  --output novosibirsk-osm.jsonl.gz
```

Choose the current filename from the official site for future runs. The tool
uses named shop/amenity nodes, open ways, closed ways and multipolygon
relations. It keeps brand and multilingual name tags, uses a point inside
assembled area geometries, and excludes expired/vacant/disused features.

Licence: [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/).
Attribution: © OpenStreetMap contributors; extract by Geofabrik GmbH.
When redistributing an extracted/derived OSM database, preserve the
attribution, open-database licence, and accessibility requirements.
See <https://www.openstreetmap.org/copyright>.

### Overture Maps

Use the [official Overture Python client](https://docs.overturemaps.org/getting-data/overturemaps-py/)
to extract **only** the selected bounding box. Never download the worldwide
dataset just to look for one nearby shop.

```bash
overturemaps download --bbox=82.65,54.80,83.24,55.18 --release=2026-12-16.0 \
  -f geoparquet --type=place -o novosibirsk-overture.parquet

python tools/nearby/build_pack.py overture \
  --input novosibirsk-overture.parquet --bbox=82.65,54.80,83.24,55.18 \
  --region "Новосибирск и окрестности" --release 2026-12-16.0 \
  --license CDLA-Permissive-2.0 --output novosibirsk-overture-cdla.jsonl.gz

python tools/nearby/build_pack.py overture \
  --input novosibirsk-overture.parquet --bbox=82.65,54.80,83.24,55.18 \
  --region "Новосибирск и окрестности" --release 2026-12-16.0 \
  --license CC0-1.0 --output novosibirsk-overture-cc0.jsonl.gz
```

Check the [release calendar](https://docs.overturemaps.org/release-calendar/)
and update the explicit release value in **both** commands, because
old snapshots are no longer available once superseded. Build fresh packs
monthly; Overture has a 60-day distribution retention policy.

The generator uses the current Places taxonomy hierarchy/basic category
and supports older GeoParquet category fields. It imports named commercial
points of interest (retail, food and drink, pharmacy, fuel, banking,
cinema), excludes closed places, and reads only necessary fields rather than
copying contact information. Overture Places is a **multi-license** dataset;
see <https://docs.overturemaps.org/attribution/#places> for source notices.
The tool emits a **homogeneous** pack for either:

* [CDLA Permissive 2.0](https://cdla.dev/permissive-2-0/) providers enumerated
  in the official attribution list; when the licence field is null, use
  the documented provider default.
* [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/) AllThePlaces.

It excludes Foursquare's Apache-2.0 data (would require distribution of its
full copyright/NOTICE and licence), unknown providers, conflicting licenses
and mixed-license records. The Overture confidence calculation, an exact
property-scoped provenance annotation for a field not exported, does not
affect the licence of names and coordinates. No confidence values are
copied. Source-level licensing is intentionally conservative; not every
store in Overture will be represented. Keep the two Overture outputs and
the ODbL Geofabrik output separate. They may coexist or be queried separately
in Luna Nest; do not redistribute a combined derived database without
reviewing its licensing. Ensure the attribution/source header remains
intact along with any published output.

## Pack schema / limits

A gzip-compressed UTF-8 JSON Lines file. Example (illustrative values):

```json
{"schema":1,"source":"geofabrik","region":"Example city","generated_at":"2026-12-28T02:00:00Z","license":"ODbL-1.0","attribution":"© OpenStreetMap contributors; extract by Geofabrik GmbH. https://www.openstreetmap.org/copyright","bounds":[55.0,82.8,55.1,83.0],"source_url":"https://download.geofabrik.de/","source_release":"2026-12-26"}
{"lat":55.01,"lon":82.90,"names":["Example store"]}
```

* CLI bounds are **west,south,east,north**, as in Overture. Header bounds
  are **south,west,north,east**. Use a bbox contained in the upstream
  extract, preferably with a margin around the city. Crossing the
  antimeridian requires separate packs.
* Limits: 250,000 records, compressed ≤32 MiB, expanded ≤128 MiB,
  lines ≤8,192 bytes, region name ≤120 UTF-16 code units, at most six nonempty names of 160 characters.
  An oversized region is rejected rather than silently truncated.
* Exact duplicates are removed, but separately located outlets with
  the same brand are preserved. No promise of exhaustive/real-time coverage.
* Empty or invalid input is rejected without replacing the existing output.
* Import updated source-specific files when desired, and do not treat
  missing POIs or outdated data as evidence a store doesn't exist.

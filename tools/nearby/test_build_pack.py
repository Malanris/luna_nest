import argparse
import gzip
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import build_pack as pack

try:
    import osmium
    import pyarrow as pa
    import pyarrow.parquet as pq
    from shapely import Point
except ImportError:
    osmium = pa = pq = Point = None


def read_pack(path):
    with gzip.open(path, "rt", encoding="utf-8") as f:
        return [json.loads(x) for x in f]


OSM_FIXTURE = """<osm version="0.6" generator="test">
<node id="1" lat="55.02" lon="82.92"><tag k="shop" v="supermarket"/><tag k="name" v="Пятёрочка"/></node>
<node id="2" lat="55.01" lon="82.91"><tag k="amenity" v="bank"/><tag k="brand" v="Банк"/></node>
<node id="3" lat="54.0" lon="80.0"><tag k="shop" v="supermarket"/><tag k="name" v="Outside"/></node>
<node id="4" lat="55.03" lon="82.93"><tag k="shop" v="vacant"/><tag k="name" v="Closed"/></node>
<node id="5" lat="55.01" lon="82.90"/>
<node id="6" lat="55.01" lon="82.91"/>
<node id="7" lat="55.02" lon="82.91"/>
<node id="8" lat="55.02" lon="82.90"/>
<node id="9" lat="55.03" lon="82.93"/>
<node id="10" lat="55.03" lon="82.94"/>
<node id="11" lat="55.04" lon="82.94"/>
<node id="12" lat="55.04" lon="82.93"/>
<way id="1"><nd ref="5"/><nd ref="6"/><nd ref="7"/><nd ref="8"/><nd ref="5"/>
 <tag k="shop" v="supermarket"/><tag k="name" v="Магнит"/></way>
<way id="2"><nd ref="9"/><nd ref="10"/><nd ref="11"/><nd ref="12"/><nd ref="9"/></way>
<relation id="1"><member type="way" ref="2" role="outer"/>
 <tag k="type" v="multipolygon"/><tag k="shop" v="supermarket"/><tag k="name" v="Лента"/></relation>
</osm>"""


class BuildPackTest(unittest.TestCase):
    def cli(self, source, src, dest, *extra, bbox="82.8,55.0,83.0,55.1", ok=True):
        result = subprocess.run(
            [sys.executable, str(Path(pack.__file__)), source, "--input", str(src), "--output",
             str(dest), "--bbox=" + bbox, "--region", "Тест", "--release", "2026-12-16.0", *extra],
            capture_output=True, text=True,
        )
        self.assertEqual(result.returncode == 0, ok, result.stderr)
        return result

    def test_bounds_and_names(self):
        self.assertEqual(pack.parse_bounds("82.8,55,83,55.1"), (55., 82.8, 55.1, 83.))
        for bad in ["nan,5,6,7", "3,4,2,5", "1,91,3,95", "1,2,3", "1,2,181,4"]:
            with self.assertRaises(argparse.ArgumentTypeError):
                pack.parse_bounds(bad)
        self.assertEqual(pack.clean_names([None, 42, " A\nB ", "A B", "я"*180, *"cdefghi"]),
                         ["A B", "я"*160, "c", "d", "e", "f"])

    def test_license_guard(self):
        self.assertEqual(pack.overture_license({"sources":[{"dataset":"meta","license":None}]}), pack.CDLA)
        self.assertEqual(pack.overture_license({"sources":[{"dataset":"AllThePlaces","license":pack.CC0},
            {"dataset":"Overture","license":pack.CDLA,"property":"/properties/confidence"}]}), pack.CC0)
        for sources in ([{"dataset":"Foursquare","license":"Apache-2.0"}],
                        [{"dataset":"unknown","license":pack.CDLA}],
                        [{"dataset":"AllThePlaces","license":pack.CDLA}],
                        [{"dataset":"meta","license":pack.CDLA},{"dataset":"AllThePlaces","license":pack.CC0}],
                        [{"dataset":"Overture","license":pack.CDLA,"property":"/geometry"}], []):
            self.assertIsNone(pack.overture_license({"sources":sources}))

    @unittest.skipIf(osmium is None, "optional data conversion packages missing")
    def test_geofabrik_cli_nodes_ways_relations(self):
        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            osm = d / "fixture.osm"
            pbf = d / "fixture.osm.pbf"
            osm.write_text(OSM_FIXTURE,encoding="utf-8")
            with osmium.SimpleWriter(pbf) as writer:
                for obj in osmium.FileProcessor(osm):
                    writer.add(obj)
            out = d / "city.jsonl.gz"
            self.cli("geofabrik", pbf, out)
            head, *rows = read_pack(out)
            self.assertEqual((head["schema"], head["source"], head["license"], head["bounds"]),
                             (1, "geofabrik", pack.ODBL, [55.,82.8,55.1,83.]))
            self.assertEqual({name for row in rows for name in row["names"]},
                             {"Пятёрочка", "Банк", "Магнит", "Лента"})
            self.assertTrue(all(pack.in_bounds(r["lat"],r["lon"],head["bounds"]) for r in rows))
            self.assertIn("OpenStreetMap contributors",head["attribution"])
            self.cli("geofabrik", pbf, out, bbox="90,60,91,61", ok=False)
            self.assertEqual(read_pack(out), [head,*rows], "failed pack cannot replace prior data")

    @unittest.skipIf(pa is None, "optional data conversion packages missing")
    def test_overture_cli_realistic_parquet_schema(self):
        with tempfile.TemporaryDirectory() as d:
            d=Path(d)
            def row(name, dataset, license, lon=82.9, status="open", kind="supermarket"):
                return dict(geometry=Point(lon,55.02).wkb,
                            names={"primary":name,"common":{"ru":name}},
                            brand={"names":{"primary":name,"common":{"en":"Brand "+name}}},
                            sources=[{"dataset":dataset,"license":license,"property":""},
                                     {"dataset":"Overture","license":pack.CDLA,"property":"/properties/confidence"}],
                            taxonomy={"primary":kind,"hierarchy":["shopping" if kind=="supermarket" else kind,kind]},
                            operating_status=status,basic_category=kind)
            data = [row("ЦДЛА", "meta",pack.CDLA),row("CC0","AllThePlaces",pack.CC0),
                    row("Apache","Foursquare","Apache-2.0"),row("Outside","meta",pack.CDLA,85.0),
                    row("Closed","meta",pack.CDLA,status="permanently_closed"),
                    row("Non-retail","meta",pack.CDLA,kind="playground")]
            src=d/"city.parquet"
            pq.write_table(pa.Table.from_pylist(data),src)
            for license,name in [(pack.CDLA,"ЦДЛА"),(pack.CC0,"CC0")]:
                out=d/f"{license}.jsonl.gz"
                self.cli("overture",src,out,"--license="+license)
                head,*rows=read_pack(out)
                self.assertEqual(head["license"],license)
                self.assertEqual(head["source"],"overture")
                self.assertEqual(len(rows),1)
                self.assertEqual(rows[0]["names"], [name,"Brand "+name])
                self.assertIn("Overture Maps Foundation",head["attribution"])

    def test_line_and_source_constraints(self):
        self.assertRaises(pack.PackError,pack.encode_line,{"s":"x"*(pack.MAX_LINE)})
        self.assertRaises(pack.PackError,pack.source_url,"https://not-official.example","geofabrik")
        self.assertRaises(pack.PackError,pack.source_url,"https://download.geofabrik.de/?token=secret","geofabrik")
        self.assertEqual(pack.source_url("https://download.geofabrik.de/russia/","geofabrik"),
                         "https://download.geofabrik.de/russia/")


if __name__ == "__main__":
    unittest.main()

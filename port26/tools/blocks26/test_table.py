import json
import unittest
from make_table import REPORT, build, parse, custom


class TableTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.report = json.loads(REPORT.read_bytes())
        cls.table, cls.own, cls.errors = build(cls.report)

    def test_examples(self):
        for key, name in {"1:0":"stone", "1:1":"granite", "2:0":"grass_block[snowy=false]",
                          "35:14":"red_wool", "118:0":"cauldron", "118:3":"water_cauldron[level=3]"}.items():
            self.assertEqual(self.table[key], "minecraft:" + name)
        name, props = parse(self.table["53:0"])
        self.assertEqual((name, props["facing"], props["half"]), ("minecraft:oak_stairs", "east", "bottom"))
        self.assertEqual(self.own["1043:0"], "honoka:mc189_build_iron")
        self.assertEqual(custom("oak_slab", "slab", 1)[1], {"type":"top"})

    def test_coverage(self):
        self.assertFalse(self.errors.keys() & self.table.keys())
        self.assertEqual(set(self.errors.values()), {"no legacy state"})
        for i in range(198):
            for m in range(16):
                key = f"{i}:{m}"
                self.assertTrue(key in self.table or key in self.errors)
        for key, value in self.table.items():
            if key in self.own:
                self.assertTrue(value.startswith("honoka:"))
                continue
            name, props = parse(value)
            states = self.report[name]["states"]
            self.assertTrue(any(props.items() <= s.get("properties", {}).items() for s in states), key)


if __name__ == "__main__":
    unittest.main()

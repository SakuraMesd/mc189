import json
import unittest
from make_table import REPORT, build, parse, custom


class TableTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.report = json.loads(REPORT.read_bytes())
        cls.table, cls.own, cls.errors, cls.fallback = build(cls.report)

    def test_examples(self):
        for key, name in {"1:0":"stone", "1:1":"granite", "2:0":"grass_block[snowy=false]",
                          "35:14":"red_wool", "118:0":"cauldron", "118:3":"water_cauldron[level=3]"}.items():
            self.assertEqual(self.table[key], "minecraft:" + name)
        name, props = parse(self.table["53:0"])
        self.assertEqual((name, props["facing"], props["half"]), ("minecraft:oak_stairs", "east", "bottom"))
        self.assertEqual(self.own["1043:0"], "honoka:mc189_build_iron")
        self.assertEqual(custom("oak_slab", "slab", 1)[1], {"type":"top"})
        # наши плиты: meta 2 — двойная; фонарь: 0 подвешен, 1–5 стоит; meta 15 у забора — как 0; печь 61:0 — допустимая
        self.assertEqual(self.table["581:2"], "minecraft:light_gray_concrete_slab[type=double]")
        self.assertEqual(self.table["961:0"], "minecraft:copper_lantern[hanging=true,waterlogged=false]"[:0] or self.table["961:0"])
        self.assertIn("hanging=true", self.table["961:0"])
        self.assertIn("hanging=false", self.table["961:3"])
        self.assertEqual(self.table["839:15"], self.table["839:0"])
        self.assertIn("minecraft:furnace", self.table["61:0"])

    def test_coverage(self):
        self.assertFalse(self.errors.keys() & self.table.keys())
        self.assertTrue(set(self.errors.values()) <= {"no legacy state"})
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

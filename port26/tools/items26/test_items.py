import json
import unittest
from make_items import build, convert, REPORT


class Items(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.t, cls.errors = build()

    def test_examples(self):
        self.assertEqual(self.t["276:0"]["id"],"minecraft:diamond_sword")
        self.assertEqual(self.t["35:14"]["id"],"minecraft:red_wool")
        self.assertEqual(self.t["373:8193"]["components"]["minecraft:potion_contents"]["potion"], "minecraft:regeneration")
        self.assertEqual(self.t["373:16385"]["id"],"minecraft:splash_potion")

    def test_registry(self):
        ids = json.loads(REPORT.read_bytes())["minecraft:item"]["entries"]
        for k, item in self.t.items():
            ident = item["id"]
            self.assertRegex(ident, r"^(honoka|minecraft):[a-z0-9_./-]+$")
            if ident.startswith("minecraft:"):
                self.assertIn(ident, ids, k)
            elif int(k.split(":")[0]) >= 5000:
                self.assertRegex(item["components"]["minecraft:item_model"],r"^honoka:[a-z0-9_./-]+$")
        self.assertFalse(self.t.keys() & self.errors.keys())

    def test_components(self):
        c = convert(self.t,299,8,{"ench":[{"id":0,"lvl":2}],"display":{"color":234}})["components"]
        self.assertEqual(c["minecraft:enchantments"]["minecraft:protection"],2)
        self.assertEqual(c["minecraft:dyed_color"],234)
        self.assertEqual(c["minecraft:damage"],8)
        b = convert(self.t,387,0,{"pages":['{"text":"a"}'],"author":"b","title":"c"})
        self.assertEqual(b["components"]["minecraft:written_book_content"]["pages"][0],{"text":"a"})
        self.assertEqual(self.t["5000:0"]["components"]["minecraft:custom_data"]["honoka_id"],5000)


if __name__ == "__main__":
    unittest.main()

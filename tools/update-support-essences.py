"""从 Atlas Academy 国服 EquipFaces 生成离线匹配特征，缓存放在 build/ce-probe。
运行 python tools/update-support-essences.py，需要 Pillow 和 numpy。
更新国服技能数据时先删除缓存的 nice-cn.json。
"""
import base64
import json
from pathlib import Path
from urllib.request import Request, urlopen

import numpy as np
from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
CACHE = ROOT / "build/ce-probe"
OUT = ROOT / "app/src/main/assets/support-essences.tsv"
# 常用输出、周回、羁绊、QP、戴冠等礼装，按选择器的显示顺序。
IDS = [
    48, 34, 910, 988, 330, 80, 1080, 1121, 1149, 1949, 2020, 2052, 2124, 2142, 2209, 2509,
    1797, 36, 197, 2116, 67, 40, 241, 261, 309, 390, 400, 427, 646, 683, 871, 1458, 1485,
    1691, 28, 18, 35, 1413, 263, 52, 1474, 1126, 1002, 1129, 926, 906, 2115,
    861, 1012, 178, 242, 1214, 1273, 1314, 1384, 1467, 1508, 1565, 1605, 1693, 1726, 1828,
    1922, 2232, 2239, 2264, 2403, 2404, 2442, 2472, 2494, 2510,
]
ALIASES = {
    48: "黑杯", 34: "宝石翁", 910: "午茶", 988: "小达芬奇 贝拉丽莎 QP",
    330: "午餐", 80: "大达芬奇 QP", 1080: "芙尔摩斯 QP", 1121: "晚餐",
    197: "海叔 雪城", 2116: "希耶尔 CIEL", 67: "2030", 241: "牛魔王",
    261: "相扑", 309: "美游", 400: "魔性菩萨", 390: "醉贞", 1458: "白宝石翁",
    1691: "泥雨", 28: "虚数", 1474: "海洋飞行者", 1949: "NFF",
}


def grants_support_bond(ce):
    # 固定点数和百分比加成都算，排除技能注明「作为助战时无效」的效果。
    return any(
        value.get("ApplySupportSvt") != 0
        and (value.get("AddCount", 0) > 0 or value.get("RateCount", 0) > 0)
        for skill in ce["skills"]
        for func in skill["functions"] if func["funcType"] == "servantFriendshipUp"
        for value in func["svals"]
    )


def cached(name, url):
    path = CACHE / name
    if not path.exists():
        req = Request(url, headers={"User-Agent": "fgobot support-template updater"})
        with urlopen(req, timeout=30) as res:
            content = res.read()
        path.write_bytes(content)
    return path


def descriptor(path):
    # 150×68 纹理在游戏中按宽 236 等比居中。和 SupportEssenceReader 同一取样区。
    with Image.open(path) as im:
        assert im.size == (150, 68), path
        pixels = np.asarray(im.convert("RGB").resize((236, 107), Image.Resampling.BILINEAR))
    cells = pixels[24:68, 42:186].reshape(22, 2, 72, 2, 3).mean(axis=(1, 3))
    return base64.b64encode(cells.astype("uint8").tobytes()).decode("ascii")


if __name__ == "__main__":
    CACHE.mkdir(exist_ok=True, parents=True)
    index = cached("nice-cn.json", "https://api.atlasacademy.io/export/CN/nice_equip.json")
    records = {c["collectionNo"]: c for c in json.loads(index.read_bytes())}
    bond_ids = {n for n, ce in records.items() if grants_support_bond(ce)}
    lines = []
    for number in IDS + sorted(bond_ids.difference(IDS)):
        ce = records[number]
        url = ce["extraAssets"]["equipFace"]["equip"][str(ce["id"])]
        assert url.startswith("https://static.atlasacademy.io/CN/EquipFaces/")
        feature = descriptor(cached(f"{number}.png", url))
        aliases = ALIASES.get(number, "")
        if number in bond_ids:
            aliases = f"{aliases} 羁绊 牵绊".strip()
        lines.append(f"{number}\t{ce['name']}\t{aliases}\t{feature}\n")
    OUT.write_text("".join(lines), encoding="utf-8", newline="\n")

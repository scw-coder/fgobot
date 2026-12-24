#!/usr/bin/env python3
"""重新抓取从者名录，更新 app/src/main/assets/servants.tsv。

**这份数据是离线打包的**：App 运行时只读 assets 里的这个文件，不联网。
要更新就手动跑这个脚本，跟着版本走——刻意不做 App 内实时更新。

职介、星级另取自 Atlas Academy 的 `export/JP/basic_servant.json`（单次请求），
按 `collectionNo` 对上 Mooncell 的 `id`（2026-11-02 人工核对过当时 481 条两边编号逐一一致；
脚本每次跑都校验每个 id 在 Atlas 里存在，对不上就不落盘）。

用法：
    python tools/update-servants.py            # 抓取并更新
    python tools/update-servants.py --dry-run  # 只看会变什么，不写文件

### 为什么用 api.php 而不是直接爬页面

fgo.wiki 的 robots.txt（User-agent: *）：
    Allow:    /w/          正常条目页可抓
    Disallow: /index.php   所以 action=raw 那条捷径不能用
    Disallow: /images/     图片素材禁止抓取——本脚本不碰任何素材

api.php 没有 Disallow，且对服务端比渲染 HTML 更轻。

### MediaWiki 的礼节（不是可选项）

- 描述性 User-Agent：通用 UA 会被直接拒
- maxlag=5：服务端滞后时自动退让
- 只发 1 次请求：整份名录在一个页面里，没有分页、不需要遍历

Atlas Academy 那边同样：同一个描述性 UA、只发 1 次请求（一个静态导出文件）。

### 安全阀

抓回来的数据先校验再落盘。校验不过就**保留旧文件并退出非零**——
一次坏的抓取静默覆盖掉好文件，正是本项目最该防的那种无声失败。
"""
import argparse
import json
import os
import re
import sys
import urllib.parse
import urllib.request
from datetime import date

PAGE = "英灵图鉴/数据"
API = "https://fgo.wiki/api.php"
UA = ("fgobot-axis-editor/0.1 (personal, non-commercial; MediaWiki API; "
      "respects robots.txt and maxlag)")
ASSET = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "servants.tsv")
LICENSE = "CC BY-NC-SA 4.0"
ATLAS = "https://api.atlasacademy.io/export/JP/basic_servant.json"
COLUMNS = ["id", "cn", "jp", "en", "page", "alias", "method", "class", "rarity"]

# Atlas `className` -> App 里 `fgobot.vision.ServantClass` 的枚举名。
# 15 个常规职介一一对应；其余特殊职介并入常规职介，职介只用于显示，不影响认人：
# - beastEresh（id 417）、unBeastOlgaMarie（id 444 U－奥尔加玛丽）：可用从者，名字唯一；
# - loreGrandCaster（id 83 所罗门）、beastI/II/IIIR/IIIL/IV/VII（id 151/149/168/240/333/460）、
#   uOlgaMarie*Collection（id 411/412/436/443 E－玛丽四形态）：Atlas type 都是
#   enemyCollectionDetail，只作敌方出现，永远不进助战列表。
#   （以上 id 与 type 取自 2026-11-02 的 basic_servant.json。）
# 不在表里的 className 一律校验失败——Atlas 出了新职介要人来决定怎么归。
CLASS_MAP = {
    "saber": "SABER", "archer": "ARCHER", "lancer": "LANCER", "rider": "RIDER",
    "caster": "CASTER", "assassin": "ASSASSIN", "berserker": "BERSERKER",
    "shielder": "SHIELDER", "ruler": "RULER", "avenger": "AVENGER",
    "alterEgo": "ALTER_EGO", "moonCancer": "MOON_CANCER", "foreigner": "FOREIGNER",
    "pretender": "PRETENDER", "beast": "BEAST",
    "beastEresh": "BEAST", "unBeastOlgaMarie": "BEAST", "loreGrandCaster": "CASTER",
    "beastI": "BEAST", "beastII": "BEAST", "beastIIIR": "BEAST", "beastIIIL": "BEAST",
    "beastIV": "BEAST", "beastVII": "BEAST",
    "uOlgaMarieFlareCollection": "BEAST", "uOlgaMarieAquaCollection": "BEAST",
    "uOlgaMarieGrandCollection": "BEAST", "uOlgaMarieStellarCollection": "BEAST",
}


def fetch() -> str:
    q = urllib.parse.urlencode({
        "action": "parse", "page": PAGE, "prop": "wikitext",
        "format": "json", "formatversion": "2", "maxlag": "5",
    })
    req = urllib.request.Request(API + "?" + q, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=60) as r:
        body = r.read().decode("utf-8")
    d = json.loads(body)
    if "error" in d:
        sys.exit("API 返回错误：%s" % d["error"])
    return d["parse"]["wikitext"]


def fetch_atlas():
    """`collectionNo -> 该从者的 Atlas 记录`（用到 className、rarity）。只发 1 次请求。"""
    req = urllib.request.Request(ATLAS, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=60) as r:
        body = r.read().decode("utf-8")
    return {int(s["collectionNo"]): s for s in json.loads(body)}


def parse(wikitext: str):
    recs = []
    for block in re.split(r"\n\s*\n", wikitext):
        r = {}
        for line in block.strip().splitlines():
            line = line.strip()
            if "=" not in line:
                continue
            k, v = line.split("=", 1)
            k = k.strip()
            if re.fullmatch(r"[a-z_]+", k):
                r[k] = v.strip()
        if "id" in r and "name_cn" in r:
            recs.append(r)
    return sorted(recs, key=lambda r: int(r["id"]))


def validate(recs, old_count, atlas):
    """不过就退出。宁可保留旧文件，也不要用一份可疑的数据覆盖它。"""
    errs = []
    if not recs:
        errs.append("一条记录都没解析出来")
    ids = [int(r["id"]) for r in recs]
    if ids != list(range(1, len(ids) + 1)):
        gaps = sorted(set(range(1, max(ids) + 1)) - set(ids)) if ids else []
        errs.append("id 不是从 1 连续：缺 %s" % (gaps[:10] or "（顺序错乱）"))
    if old_count and len(recs) < old_count:
        errs.append("条数变少了（%d -> %d）——从者只会增加，变少说明抓取不完整"
                    % (old_count, len(recs)))
    for r in recs:
        for f in ("name_cn", "name_jp", "name_en", "name_link"):
            v = r.get(f, "")
            if "\t" in v or "|" in v or "\n" in v:
                errs.append("id=%s 的 %s 含分隔符，会破坏 TSV：%r" % (r["id"], f, v))
        if not r.get("name_cn"):
            errs.append("id=%s 中文名为空" % r["id"])
        a = atlas.get(int(r["id"]))
        if a is None:
            errs.append("id=%s 在 Atlas Academy 里找不到（collectionNo 对不上）" % r["id"])
            continue
        if a.get("className") not in CLASS_MAP:
            errs.append("id=%s 的 Atlas className=%r 不在映射表里" % (r["id"], a.get("className")))
        if type(a.get("rarity")) is not int or not 0 <= a["rarity"] <= 5:
            errs.append("id=%s 的 Atlas rarity=%r 不在 0..5" % (r["id"], a.get("rarity")))
    return errs


def read_old():
    if not os.path.exists(ASSET):
        return [], 0
    names = []
    with open(ASSET, encoding="utf-8") as f:
        for line in f:
            if line.startswith("#") or not line.strip():
                continue
            names.append(line.split("\t")[1])
    return names, len(names)


def render(recs, atlas) -> str:
    out = [
        "# FGO 从者索引（仅名称，不含任何游戏素材）",
        "# 数据来源：Mooncell https://fgo.wiki/w/%s" % PAGE,
        "# 职介、星级来源：Atlas Academy https://atlasacademy.io",
        "# 抓取日期：%s   条数：%d" % (date.today().isoformat(), len(recs)),
        "# 许可：%s —— 署名 / 非商业 / 相同方式共享。App 内须有一处可见署名。" % LICENSE,
        "# 注意：本表为日服已实装从者；国服(B服)实装数少于此，故表中有部分从者国服尚无。",
        "# 列：" + "\t".join(COLUMNS).replace("alias", "alias(|分隔)"),
    ]
    for r in recs:
        alias = "|".join(a for a in (r.get("name_other") or "").split("&") if a)
        a = atlas[int(r["id"])]
        out.append("\t".join([
            r["id"], r["name_cn"], r.get("name_jp", ""), r.get("name_en", ""),
            r.get("name_link", ""), alias, r.get("method", ""),
            CLASS_MAP[a["className"]], str(a["rarity"]),
        ]))
    return "\n".join(out) + "\n"


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--dry-run", action="store_true", help="只看会变什么，不写文件")
    args = ap.parse_args()

    old_names, old_count = read_old()
    print("当前 assets 里有 %d 条" % old_count)

    print("抓取 %s ..." % PAGE)
    recs = parse(fetch())
    print("解析出 %d 条" % len(recs))

    print("抓取 %s ..." % ATLAS)
    atlas = fetch_atlas()
    print("Atlas 有 %d 条" % len(atlas))

    errs = validate(recs, old_count, atlas)
    if errs:
        print("\n校验未通过，**不覆盖**现有文件：", file=sys.stderr)
        for e in errs:
            print("  - " + e, file=sys.stderr)
        return 1

    new_names = [r["name_cn"] for r in recs]
    added = [n for n in new_names if n not in set(old_names)]
    removed = [n for n in old_names if n not in set(new_names)]
    print("\n新增 %d 条：%s" % (len(added), "、".join(added[:20]) or "（无）"))
    if removed:
        print("消失 %d 条（**异常，请人工确认**）：%s" % (len(removed), "、".join(removed[:20])))

    if args.dry_run:
        print("\n--dry-run，未写文件。")
        return 0

    # 先在内存里渲染完再打开文件：open("w") 会先截断，渲染若抛异常就把好文件清空了。
    text = render(recs, atlas)
    with open(ASSET, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)
    print("\n已更新 %s（%d 条）" % (os.path.normpath(ASSET), len(recs)))
    print("下一步：跑 ./gradlew :app:testDebugUnitTest 确认 ServantIndexTest 仍绿。")
    return 0


if __name__ == "__main__":
    sys.exit(main())

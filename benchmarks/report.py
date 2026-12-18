"""Turns a results directory of run-linux.sh into the tables and charts of BENCHMARKS.md.

python3 -I benchmarks/report.py target/jmh-<date>                                          # prints the tables
python3 -I benchmarks/report.py target/jmh-<date> --write BENCHMARKS.md --write README.md  # fills them in

With --write, the text between <!-- report:<name> --> and <!-- /report --> is replaced, and the charts are drawn into
benchmarks/charts next to the first document. A section whose suite was not run is left as it is.
"""

import argparse
import datetime
import json
import re
import statistics
import sys
from html import escape
from pathlib import Path

SCHEMES = {
    "light": dict(text="#11151a", muted="#56606c", line="#aab4bf", accent="#256c64", other="#8a96a3"),
    "dark": dict(text="#f1f3f5", muted="#959fab", line="#3f4a57", accent="#43cdbd", other="#667382"),
}
NO_BREAK = " "
NS = {"ns/op": 1, "us/op": 1e3, "ms/op": 1e6, "s/op": 1e9}
MARKER = re.compile(r"(<!-- report:([a-z-]+) -->\n)(.*?)(<!-- /report -->)", re.S)
KNOWN = {"clients-time", "clients-memory", "runtimes-time", "runtimes-memory", "codecs", "readme", "run", "errors", "setup"}

OPERATIONS = [
    ("getOne", "Read one product by id"),
    ("searchTen", "Search, 10 hits"),
    ("searchThousand", "Search, 1,000 hits"),
    ("aggregate", "Terms with an average, 10,000 products"),
    ("saveOne", "Save one product"),
    ("saveHundred", "Save 100 products in one bulk"),
    ("updateOne", "Update one field"),
]
CLIENTS = [("opensearch-java", "Official Java client"), ("opensearch4s-cats", "**opensearch4s**"), ("elastic4s", "elastic4s")]
RUNTIMES = [
    ("opensearch-java", "Official Java client"),
    ("opensearch4s-cats", "cats-effect"),
    ("opensearch4s-zio", "ZIO"),
    ("opensearch4s-rapid", "rapid"),
    ("opensearch4s-kyo", "Kyo"),
]
CODECS = [
    ("Jsoniter", "jsoniter-scala"),
    ("Opensearch4s", "opensearch4s JsonCodec"),
    ("Jackson", "Jackson"),
    ("ZioJson", "zio-json"),
    ("Circe", "circe"),
]
SUITES = {"Client": "the clients", "ProductCodec": "the codecs"}


def load(results, suite):
    path = results / f"{suite}.json"
    if not path.exists():
        return None
    found = {}
    for row in json.loads(path.read_text(encoding="utf8")):
        metric = row["primaryMetric"]
        unit = NS[metric["scoreUnit"]]
        key = (row["benchmark"].rsplit(".", 1)[1], *row.get("params", {}).values())
        found[key] = dict(
            time=metric["score"] * unit,
            error=metric["scoreError"] * unit,
            memory=row["secondaryMetrics"]["gc.alloc.rate.norm"]["score"],
        )
    return found


def digits(value):
    return f"{value:,.0f}" if value >= 100 else f"{value:.1f}" if value >= 10 else f"{value:.2f}"


def scaled(values, steps):
    size, unit = next((step for step in steps if max(values) >= step[0]), steps[-1])
    return [f"{digits(value / size)} {unit}" for value in values]


def times(values):
    return scaled(values, [(1e6, "ms"), (1e3, "µs"), (1, "ns")])


def millis(values):
    return [f"{value / 1e6:.2f} ms" if value < 1e7 else f"{value / 1e6:.1f} ms" for value in values]


def sizes(values):
    return scaled(values, [(1 << 20, "MB"), (1 << 10, "KB"), (1, "B")])


def table(corner, columns, rows):
    lines = [f"| {corner} | {' | '.join(columns)} |", f"| --- |{' ---: |' * len(columns)}"]
    for name, cells in rows:
        lines.append(f"| {name} | {' | '.join(cell.replace(' ', NO_BREAK) for cell in cells)} |")
    return "\n".join(lines)


def chart(folder, name, title, description, panels):
    width, left, right, bar, step = 480, 176, 72, 18, 30
    for scheme, ink in SCHEMES.items():
        y, body = 26, []
        for heading, rows, shown in panels:
            body.append(f'<text x="0" y="{y}" font-size="15" font-weight="600" fill="{ink["text"]}">{escape(heading)}</text>')
            top = y + 14
            longest = max(value for _, value in rows)
            for i, (label, value) in enumerate(rows):
                row = top + i * step
                ours = label.startswith("opensearch4s")
                length = max(4, value / longest * (width - left - right))
                weight = ' font-weight="600"' if ours else ""
                body.append(f'<text x="{left - 12}" y="{row + 14}" text-anchor="end" font-size="15"{weight} fill="{ink["text"]}">{escape(label)}</text>')
                body.append(
                    f'<path d="M{left} {row}h{length - 4:.1f}a4 4 0 0 1 4 4v{bar - 8}a4 4 0 0 1 -4 4H{left}z" fill="{ink["accent" if ours else "other"]}"/>'
                )
                body.append(f'<text x="{left + length + 8:.1f}" y="{row + 14}" font-size="15"{weight} fill="{ink["text"]}">{escape(shown[i])}</text>')
            bottom = top + len(rows) * step - (step - bar)
            body.append(f'<path d="M{left} {top - 4}V{bottom + 4}" stroke="{ink["line"]}"/>')
            y = bottom + 46
        height = y - 34
        svg = (
            f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {width} {height}" width="{width}" height="{height}" role="img" '
            f"font-family=\"'IBM Plex Sans', 'Segoe UI', Helvetica, Arial, sans-serif\">\n"
            f"<title>{escape(title)}</title>\n<desc>{escape(description)}</desc>\n" + "\n".join(body) + "\n</svg>\n"
        )
        folder.mkdir(parents=True, exist_ok=True)
        (folder / f"{name}-{scheme}.svg").write_text(svg, encoding="utf8", newline="\n")


def operations(client, stacks, measure):
    shown = millis if measure == "time" else sizes
    rows = [(title, shown([client[(op, stack)][measure] for stack, _ in stacks])) for op, title in OPERATIONS]
    return table("Operation", [label for _, label in stacks], rows)


def codecs(found):
    columns = []
    for way in ("read", "write"):
        for measure, shown in (("time", times), ("memory", sizes)):
            columns.append(shown([found[(way + codec,)][measure] for codec, _ in CODECS]))
    rows = [(f"**{label}**" if codec == "Opensearch4s" else label, [column[i] for column in columns]) for i, (codec, label) in enumerate(CODECS)]
    return table("Codec", ["Read: time", "Read: memory", "Write: time", "Write: memory"], rows)


def readme(client):
    stacks = [("opensearch4s-cats", "**opensearch4s**"), ("opensearch-java", "Official Java client"), ("elastic4s", "elastic4s")]
    rows = []
    for op, title, measure in (
        ("searchThousand", "Search, 1,000 hits", "time"),
        ("searchThousand", "Search, 1,000 hits: memory", "memory"),
        ("saveHundred", "Save 100 products in one bulk", "time"),
        ("getOne", "Read one product by id", "time"),
    ):
        shown = (millis if measure == "time" else sizes)([client[(op, stack)][measure] for stack, _ in stacks])
        rows.append((title, [f"**{shown[0]}**", *shown[1:]]))
    return table("Operation", [label for _, label in stacks], rows)


def errors(results):
    sentences = []
    for suite, what in SUITES.items():
        found = load(results, suite)
        if found is None:
            continue
        ratios = {" ".join(key): row["error"] / row["time"] * 100 for key, row in found.items()}
        worst = max(ratios, key=ratios.get)
        median = statistics.median(ratios.values())
        sentence = f"For {what}, JMH's 99.9% error is at most {ratios[worst]:.0f}% of the score, and {median:.0f}% in the median."
        if ratios[worst] > 10:
            sentence += f" The widest is `{worst}`."
        sentences.append(sentence)
    return " ".join(sentences) + " Read smaller differences as none."


def artifact(jars, name, major=""):
    for jar in jars:
        found = re.fullmatch(re.escape(name) + r"(?:_3|_2\.13)?-(" + re.escape(major) + r"\d[\w.\-]*)\.jar", jar)
        if found:
            return found.group(1)
    return "?"


def machine(results):
    path = results / "machine.txt"
    if not path.exists():
        return "not recorded"
    facts = {}
    for line in path.read_text(encoding="utf8").splitlines():
        if line.startswith("model name"):
            model = re.sub(r"\(R\)|\(TM\)|\bCPU\b|@.*$|^\s*\d+(st|nd|rd|th) Gen", "", line.split(":", 1)[1])
            facts["cpu"] = " ".join(model.split())
        elif line.startswith("MemTotal"):
            facts["memory"] = f"{round(int(line.split()[1]) / (1 << 20))} GB RAM"
        elif line.startswith("PRETTY_NAME"):
            facts["os"] = re.sub(r"(\d+\.\d+)\.\d+ LTS", r"\1", line.split("=", 1)[1].strip('"'))
        elif "microsoft" in line.lower():
            facts["wsl"] = "in WSL 2"
    system = " ".join(filter(None, (facts.get("os"), facts.get("wsl"))))
    return ", ".join(filter(None, (facts.get("cpu"), facts.get("memory"), system)))


def jvm(results):
    path = results / "java.txt"
    if not path.exists():
        return "not recorded"
    text = path.read_text(encoding="utf8")
    vendor = re.search(r"Runtime Environment (\w+)-([\d.]+)", text)
    plain = re.search(r'version "([\d.]+)"', text)
    name = f"{vendor.group(1)} {vendor.group(2)}" if vendor else f"JDK {plain.group(1)}" if plain else "?"
    return f"{name}, G1, a 1 GB heap"


def opensearch(results):
    path = results / "opensearch.json"
    version = json.loads(path.read_text(encoding="utf8"))["version"]["number"] if path.exists() else "?"
    return f"{version}, a single node, a 4 GB heap"


def setup(results):
    lib = results / "lib"
    jars = sorted(p.name for p in lib.glob("*.jar")) if lib.exists() else []
    if not jars and (results / "jars.sha256").exists():
        jars = sorted(line.split()[-1].lstrip("*") for line in (results / "jars.sha256").read_text(encoding="utf8").splitlines() if line.strip())

    def v(name, major=""):
        return artifact(jars, name, major)

    rows = [
        ("Machine", machine(results)),
        ("OpenSearch", opensearch(results)),
        ("JVM", jvm(results)),
        ("Clients", f"opensearch-java {v('opensearch-java')} with Jackson {v('jackson-databind', '2.')}, elastic4s {v('elastic4s-core')} with circe {v('circe-core')}"),
        ("Codecs", f"jsoniter-scala {v('jsoniter-scala-core')}, circe {v('circe-core')}, zio-json {v('zio-json')}, Jackson {v('jackson-databind', '2.')}"),
        ("Runtimes", f"cats-effect {v('cats-effect')}, fs2 {v('fs2-core')}, ZIO {v('zio')}, rapid {v('rapid-core')}, Kyo {v('kyo-core')}"),
        ("Scala and JMH", f"Scala {v('scala3-library')}, JMH {v('jmh-core')}"),
    ]
    return "\n".join(["| | |", "| --- | --- |", *(f"| {name} | {value} |" for name, value in rows)])


def measured(results):
    stamp = re.search(r"(\d{8})T\d{6}Z", results.resolve().name)
    if stamp:
        day = datetime.datetime.strptime(stamp.group(1), "%Y%m%d").date()
    else:
        day = datetime.date.fromtimestamp(next(results.glob("*.json")).stat().st_mtime)
    revision = results / "revision.txt"
    at = f", at commit `{revision.read_text(encoding='utf8').strip()[:7]}`" if revision.exists() else ""
    return f"Measured with [JMH](https://github.com/openjdk/jmh) on {day:%B} {day.day}, {day.year}{at}."


def sections(results):
    client = load(results, "Client")
    found = load(results, "ProductCodec")
    made = {}
    if client is not None:
        made["clients-time"] = operations(client, CLIENTS, "time")
        made["clients-memory"] = operations(client, CLIENTS, "memory")
        made["runtimes-time"] = operations(client, RUNTIMES, "time")
        made["runtimes-memory"] = operations(client, RUNTIMES, "memory")
        made["readme"] = readme(client)
    if found is not None:
        made["codecs"] = codecs(found)
    if client is not None or found is not None:
        made["run"] = measured(results)
        made["errors"] = errors(results)
        made["setup"] = setup(results)
    return made, client, found


def draw(folder, client, found):
    if client is not None:
        stacks = [("opensearch4s-cats", "opensearch4s"), ("opensearch-java", "Official Java client"), ("elastic4s", "elastic4s")]
        picked = [(label, client[("searchThousand", stack)]) for stack, label in stacks]
        chart(
            folder,
            "clients",
            "A search that returns 1,000 products from OpenSearch",
            "Time and memory for opensearch4s on cats-effect, the official Java client and elastic4s. Shorter bars are better.",
            [
                ("Time to search and read 1,000 hits", [(label, r["time"]) for label, r in picked], times([r["time"] for _, r in picked])),
                ("Memory allocated on the way", [(label, r["memory"]) for label, r in picked], sizes([r["memory"] for _, r in picked])),
            ],
        )
    if found is not None:
        panels = []
        for way, heading in (("read", "JSON bytes to a case class"), ("write", "A case class to JSON bytes")):
            values = [found[(way + codec,)]["time"] for codec, _ in CODECS]
            panels.append((heading, [(label.removesuffix(" JsonCodec"), value) for (_, label), value in zip(CODECS, values)], times(values)))
        chart(folder, "codecs", "Reading and writing one product", "Time per product for five JSON codecs. Shorter bars are better.", panels)


def fill(path, made):
    raw = path.read_bytes().decode("utf8")
    crlf = "\r\n" in raw
    text = raw.replace("\r\n", "\n")
    seen = set()

    def replace(match):
        name = match.group(2)
        if name not in KNOWN:
            raise SystemExit(f"{path}: unknown section {name}")
        seen.add(name)
        if name not in made:
            print(f"{path}: {name} is left as it is, because its suite was not run", file=sys.stderr)
            return match.group(0)
        return f"{match.group(1)}\n{made[name].strip()}\n\n{match.group(4)}"

    text = MARKER.sub(replace, text)
    if not seen:
        raise SystemExit(f"{path}: no <!-- report:... --> markers")
    path.write_bytes((text.replace("\n", "\r\n") if crlf else text).encode("utf8"))
    print(f"{path}: filled {', '.join(sorted(seen & made.keys()))}", file=sys.stderr)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("results", type=Path, help="a results directory of run-linux.sh")
    parser.add_argument("--write", type=Path, action="append", default=[], help="a document with report markers to fill in")
    options = parser.parse_args()
    made, client, found = sections(options.results)
    if not made:
        raise SystemExit(f"{options.results}: no Client.json or ProductCodec.json")
    if not options.write:
        for name, text in made.items():
            print(f"<!-- {name} -->\n\n{text}\n")
        for suite in SUITES:
            rows = load(options.results, suite)
            if rows is None:
                continue
            cells = [(f"`{' '.join(key)}`", [times([r["time"]])[0], times([r["error"]])[0], sizes([r["memory"]])[0]]) for key, r in rows.items()]
            print(f"<!-- all of {suite} -->\n\n{table('Benchmark', ['Time', '± 99.9%', 'Memory'], cells)}\n")
        return
    for path in options.write:
        fill(path, made)
    folder = options.write[0].resolve().parent / "benchmarks" / "charts"
    draw(folder, client, found)
    print(f"charts drawn in {folder}", file=sys.stderr)


if __name__ == "__main__":
    main()

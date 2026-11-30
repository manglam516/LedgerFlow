"""Query OSV for the Maven dependency:list output, including test scope."""

import argparse
import json
from pathlib import Path
import re
from urllib.request import Request, urlopen


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("dependencies", type=Path)
    parser.add_argument("report", type=Path)
    args = parser.parse_args()
    dependencies = set()
    for line in args.dependencies.read_text().splitlines():
        coordinate = line.strip().split(" ", 1)[0]
        if re.fullmatch(r"[^:]+:[^:]+:[^:]+:(?:[^:]+:)?[^:]+:(?:compile|runtime|test|provided|system)", coordinate):
            group, artifact, *_, version, scope = coordinate.split(":")
            dependencies.add((f"{group}:{artifact}", version, scope))
    if not dependencies:
        parser.error("No resolved Maven dependencies found")
    findings = []
    resolved = sorted(dependencies)
    for start in range(0, len(resolved), 100):
        batch = resolved[start:start + 100]
        query = {"queries": [{"package": {"name": package, "ecosystem": "Maven"}, "version": version}
                             for package, version, _ in batch]}
        request = Request("https://api.osv.dev/v1/querybatch", data=json.dumps(query).encode(),
                          headers={"Content-Type": "application/json"})
        with urlopen(request, timeout=45) as response:
            results = json.load(response)["results"]
        if len(results) != len(batch):
            raise RuntimeError("Incomplete response from OSV")
        for (package, version, scope), result in zip(batch, results):
            for advisory in result.get("vulns", []):
                findings.append({"package": package, "version": version, "scope": scope, "id": advisory["id"]})
    args.report.write_text(json.dumps({"coordinates_checked": len(resolved), "findings": findings}, indent=2) + "\n")
    print(f"Checked {len(resolved)} resolved Maven coordinates, found {len(findings)} advisory matches.")
    return 1 if findings else 0


if __name__ == "__main__":
    raise SystemExit(main())

"""Validate the project planning graph and required architecture documents."""
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
tasks = json.loads((ROOT / "backlog/manifest.json").read_text(encoding="utf-8"))
ids = {t["id"] for t in tasks}
assert len(ids) == len(tasks), "Duplicate task IDs"
graph = {t["id"]: t["depends_on"] for t in tasks}
by_id = {t["id"]: t for t in tasks}
for t in tasks:
    assert re.fullmatch(r"T\d{3}", t["id"]), t
    assert (ROOT / "backlog" / (t["id"] + ".md")).is_file(), t
    assert (ROOT / "agents" / (t["owner"] + ".md")).is_file(), t
    assert set(t["depends_on"]) <= ids, t
    assert t["status"] in {"todo", "in_progress", "review", "done", "blocked"}, t
    if t["status"] == "done":
        assert all(by_id[d]["status"] == "done" for d in t["depends_on"]), t
    assert (ROOT / "backlog" / (t["id"] + ".md")).read_text().count("- [ ]") >= 1 or t["status"] == "done", t
seen, visiting = set(), set()
def visit(node):
    if node in visiting:
        raise AssertionError(f"Cycle at {node}")
    if node in seen: return
    visiting.add(node)
    for dependency in graph[node]: visit(dependency)
    visiting.remove(node)
    seen.add(node)
for node in graph: visit(node)
required = [
    "README.md", "AGENTS.md", "CHANGELOG.md", "VERSION", "docs/releases.md",
    "docs/product/source-brief.md", "docs/architecture/mobile-kmp.md",
    "docs/architecture/class-contracts.md", "docs/architecture/backend.md",
    "docs/architecture/api-contract.md", "agents/README.md", "backlog/README.md",
    ".github/workflows/ci.yml", ".github/workflows/release.yml",
]
for name in required:
    assert (ROOT / name).is_file(), f"Missing: {name}"
version = (ROOT / "VERSION").read_text().strip()
assert re.fullmatch(r"\d+\.\d+\.\d+(?:-[0-9A-Za-z.-]+)?", version)
assert f"v{version}" in (ROOT / "CHANGELOG.md").read_text()
for path in ROOT.rglob("*.md"):
    # Relative Markdown references inside planning docs should resolve.
    if ".git" in path.relative_to(ROOT).parts:
        continue
    for link in re.findall(r"\]\(([^ )]+)\)", path.read_text(encoding="utf-8")):
        if "://" in link or link.startswith(("#", "mailto:")):
            continue
        target = link.split("#", 1)[0]
        if target:
            assert (path.parent / target).exists(), f"Broken link: {path} -> {link}"
api = (ROOT / "docs/architecture/api-contract.md").read_text(encoding="utf-8")
examples = re.findall(r"```json\n(.*?)\n```", api, re.S)
for example in examples:
    json.loads(example)
ready = [t["id"] for t in tasks if t["status"] == "todo" and all(by_id[d]["status"] == "done" for d in t["depends_on"])]
print(f"OK: {len(tasks)} tasks, {len(set(t['owner'] for t in tasks))} task owners, acyclic dependency graph, {len(examples)} JSON examples, version {version}")
print("Ready:", ", ".join(ready) or "none")

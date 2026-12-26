#!/usr/bin/env python3
"""Local provenance and manifest checks for the Play debug build. Requires Python 3.11+.

Run from the checkout. Pass a Gradle :dependencies --configuration
lawnWithQuickstepPlayDebugRuntimeClasspath report, merged manifest and APK when available.
This reads only the checkout, named outputs and Gradle module metadata, and sends nothing.
A declaration, a resolved artifact and a packaged entry are different observations.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tomllib
import xml.etree.ElementTree as ET
from zipfile import ZipFile

CONFIG = "lawnWithQuickstepPlayDebugRuntimeClasspath"
CACHE = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle")) / "caches/modules-2/files-2.1"
MODULE = "platform_frameworks_libs_systemui"
MANIFESTS = ["AndroidManifest-common.xml", "lawnchair/AndroidManifest.xml", "quickstep/AndroidManifest.xml",
             "quickstep/AndroidManifest-launcher.xml", "src/debug/AndroidManifest.xml"]


def sha(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


def git(*args):
    return subprocess.check_output(["git", *args], text=True).strip()


def manifest(path):
    tree = ET.parse(path).getroot()
    # Keep tools:node decisions visible in the source report, without guessing merge precedence.
    def attrs(element):
        return {key.split("}")[-1]: value for key, value in element.attrib.items()}

    return {
        "file": path.name if path.is_absolute() else str(path),
        "sha256": sha(path),
        "package": tree.get("package"),
        "permissions": [attrs(node) for node in tree if node.tag.startswith("uses-permission")],
        "queries": [dict(attrs(node), kind=node.tag) for node in tree.findall("queries/*")],
        "application": attrs(tree.find("application")),
        "components": [dict(attrs(node), kind=node.tag) for node in tree.find("application")
                       if node.tag in {"activity", "activity-alias", "provider", "service", "receiver"}],
    }


def declared():
    """Keep catalog dependency aliases separate from the resolved runtime graph."""
    with open("gradle/libs.versions.toml", "rb") as file:
        catalog = tomllib.load(file)
    coordinates = {}
    for alias, value in catalog["libraries"].items():
        if isinstance(value, str):
            coordinates[alias] = value
        else:
            module = value.get("module") or f"{value['group']}:{value['name']}"
            version = value.get("version", "<managed>")
            if isinstance(version, dict):
                version = catalog["versions"][version["ref"]]
            coordinates[alias] = f"{module}:{version}"

    # Inventory only root runtime declarations. Project libraries and their dependencies
    # are represented by Gradle's graph. A blind spot is preferable to a fabricated edge.
    for line in Path("build.gradle").read_text().splitlines():
        match = re.match(r"\s*(implementation|withQuickstepImplementation|debugImplementation|playImplementation)\b(.*)", line)
        if not match:
            continue
        scope, expr = match.groups()
        parts = re.search(r"\blibs\.(bundles\.)?([\w.]+)", expr)
        if parts:
            alias = parts[2].replace(".", "-")
            names = catalog["bundles"][alias] if parts[1] else [alias]
            for name in names:
                yield {"scope": scope, "module": coordinates[name]}
        else:
            yield {"scope": scope, "expression": expr.strip()}


def metadata(module, seen=()):
    result = {"module": module, "license": [], "source": None}
    if module in seen:
        return result
    parts = module.split(":")
    if len(parts) != 3 or not all(re.fullmatch(r"[\w.+-]+", p) and p not in {".", ".."} for p in parts):
        return result
    directory = CACHE.joinpath(*parts)
    poms = sorted(directory.glob("*/*.pom"))
    if not poms:
        return result
    pom = ET.parse(poms[0]).getroot()
    for node in pom.iter():
        node.tag = node.tag.split("}")[-1]
    result["pomSha256"] = sha(poms[0])
    result["source"] = pom.findtext("scm/url") or pom.findtext("url")
    result["license"] = [{"name": n.findtext("name"), "url": n.findtext("url")}
                         for n in pom.findall("licenses/license")]
    if not result["license"] and pom.find("parent") is not None:
        parent = ":".join(pom.findtext(f"parent/{field}", "") for field in ("groupId", "artifactId", "version"))
        inherited = metadata(parent, (*seen, module))
        if inherited["license"]:
            result["license"] = inherited["license"]
            result["source"] = result["source"] or inherited["source"]
            result["inheritedFrom"] = parent
            result["parentPomSha256"] = inherited["pomSha256"]
    result["cachedBinaries"] = [{"name": p.name, "sha256": sha(p)}
                               for p in sorted(directory.glob("*/*")) if p.suffix in {".jar", ".aar"}]
    return result


def resolved(path):
    text = path.read_text()
    graph = re.search(rf"^{CONFIG}\s*-.*?\n(.+?)(?:\n\n|\Z)", text, re.M | re.S)
    if not graph:
        raise ValueError(f"Missing {CONFIG} dependency tree")
    modules, failures, local = {}, [], set()
    for row in graph[1].splitlines():
        match = re.match(r"([ |]*)[+\\]--- (.+)", row)
        if not match:
            continue
        depth, target = match.groups()
        if "FAILED" in target or "(n)" in target:
            failures.append(target)
            continue
        if "(c)" in target:
            continue  # a constraint does not add a dependency
        if target.startswith("project "):
            local.add(target.split()[1].strip("'"))
            continue
        requested, _, selected = target.partition(" -> ")
        module = requested.split()[0]
        if selected:
            version = selected.split()[0]
            module = version if ":" in version else ":".join(module.split(":")[:2] + [version])
        if module not in modules or not depth:
            modules[module] = "direct" if not depth else "transitive"
    return {
        "commandSucceeded": "BUILD SUCCESSFUL" in text,
        "treeSha256": sha(path),
        "unresolved": failures,
        "projects": sorted(local),
        "modules": [dict(metadata(name), edge=edge) for name, edge in sorted(modules.items())],
    }


def source_assets():
    files = set(git("ls-files", "--recurse-submodules").splitlines())
    files.update(git("ls-files", "--others", "--exclude-standard").splitlines())
    for name in sorted(files):
        path = Path(name)
        if not path.is_file():
            continue
        if path.suffix in {".jar", ".aar"}:
            with ZipFile(path) as archive:
                notices = [f for f in archive.namelist() if re.search(r"(?:^|/)(?:LICENSE|NOTICE|COPYING)", f, re.I)]
            if path.name in {"WindowManager-Shell-16.jar", "SystemUI-statsd-16.jar"}:
                kind = "runtime fileTree"
            else:
                kind = "other binary in checkout"
            yield {"kind": kind, "path": name, "sha256": sha(path), "embeddedNotices": notices}
        elif (name.startswith("lawnchair/assets/") or
              re.search(r"(?:^|/)res/(?:font|raw|drawable|mipmap)[^/]*/", name)):
            header = path.read_bytes()[:2048] if path.suffix == ".xml" else b""
            yield {"kind": "asset or resource in checkout", "path": name, "sha256": sha(path),
                   "apacheHeader": b"apache.org/licenses/LICENSE-2.0" in header}


def inspect_apk(path):
    packaged = {"sha256": sha(path), "dex": [], "assets": [], "noticeFiles": [], "licensee": []}
    with ZipFile(path) as apk:
        for name in sorted(apk.namelist()):
            if re.fullmatch(r"classes\d*\.dex", name):
                data = apk.read(name)
                packaged["dex"].append({"name": name, "oldSearchMarker": b"me/xdrop/" in data or b"fuzzywuzzy" in data})
            if re.search(r"(license|notice|copying)", name, re.I):
                packaged["noticeFiles"].append(name)
            if name.startswith(("assets/", "res/font", "res/raw", "lib/")):
                packaged["assets"].append({"path": name, "sha256": hashlib.sha256(apk.read(name)).hexdigest()})
            if name == "assets/licenses.json":
                packaged["licensee"] = json.loads(apk.read(name))
    if not packaged["dex"]:
        raise ValueError("No classes DEX in APK")
    return packaged


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dependencies", type=Path)
    parser.add_argument("--merged", type=Path)
    parser.add_argument("--apk", type=Path)
    args = parser.parse_args()
    result = {
        "configuration": CONFIG,
        "base": git("rev-parse", "HEAD"),
        "systemUI": git("-C", MODULE, "rev-parse", "HEAD"),
        "sources": [manifest(Path(file)) for file in MANIFESTS if Path(file).exists()],
        "declared": list(declared()),
        "local": list(source_assets()),
        "graph": resolved(args.dependencies) if args.dependencies else None,
        "merged": manifest(args.merged) if args.merged else None,
        "packaged": inspect_apk(args.apk) if args.apk else None,
        "limits": "Entries without explicit terms need review. Cached binaries are not proof of inclusion. "
                  "Metadata can omit inherited licenses. A DEX name search cannot rule out renamed or shaded classes.",
    }
    print(json.dumps(result, indent=2, sort_keys=True))


if __name__ == "__main__":
    main()

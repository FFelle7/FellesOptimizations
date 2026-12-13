"""Inspect the single production mod. Deliberately excludes all development fixtures."""
from pathlib import Path
import hashlib
import json
import re
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / "build/libs/FellesOptimizations-0.1.0.jar"
PACKAGE = "dev/felle/optimizations/"
REQUIRED = {"META-INF/MANIFEST.MF", "fabric.mod.json", "LICENSE_FellesOptimizations",
            "COPYING_FellesOptimizations", "THIRD_PARTY.md", "assets/fellesoptimizations/icon.png"}
PRIVATE = re.compile(rb"(?i)(?:[A-Z]:[\\/](?:Users|Minecraft)|/home/|/Users/|127\.0\.0\.1|localhost:"
                     rb"|fellesopt-autobench|access[_-]?token|Fzxb|BEGIN [A-Z ]*PRIVATE KEY|server\.properties)")
DEV = ("/smoke/", "/neutral/", "/servertest/", "/AutoBench", "/TargetLab", "/test/")


def require(ok, message):
    if not ok:
        raise ValueError(message)


def verify(jar):
    with zipfile.ZipFile(jar) as z:
        names = set(z.namelist())
        require(len(names) == len(z.namelist()) and z.testzip() is None, "Duplicate or corrupt member")
        meta = json.loads(z.read("fabric.mod.json"))
        require(meta["id"] == "fellesoptimizations" and meta["environment"] == "*"
                and meta["version"] == "0.1.0" and meta["license"] == "LGPL-3.0-only", "Incorrect metadata")
        require(set(meta["depends"]) == {"minecraft", "java", "fabric-api", "fabricloader"}, "Unexpected dependencies")
        for group in meta["entrypoints"].values():
            for cls in group:
                require(cls.replace(".", "/") + ".class" in names, "Missing " + cls)
        configs = {item if isinstance(item, str) else item["config"] for item in meta["mixins"]}
        for config in configs:
            data = json.loads(z.read(config))
            for side in ("mixins", "client", "server"):
                for cls in data.get(side, []):
                    require((data["package"] + "." + cls).replace(".", "/") + ".class" in names, "Missing " + cls)
        permitted = REQUIRED | configs | {"assets/fellesoptimizations/shaders/core/instanced_" + kind + ".vsh"
                                         for kind in ("entity", "item", "particle")}
        require(permitted <= names, "Missing required assets or licenses")
        for n in names:
            if n.endswith("/"):
                continue
            require(n in permitted or (n.startswith(PACKAGE) and n.endswith(".class")
                    and not any(part in n for part in DEV)), "Unexpected member " + n)
            require(not PRIVATE.search(z.read(n)), "Check private data in " + n)
        return {"artifact": jar.name, "version": meta["version"], "entries": len(names),
                "mixins_configs": len(configs), "sha256": hashlib.sha256(jar.read_bytes()).hexdigest()}


if __name__ == "__main__":
    print(json.dumps(verify(Path(sys.argv[1]) if len(sys.argv) > 1 else JAR), indent=2))

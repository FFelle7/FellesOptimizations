"""Run and summarize paired neutral crowd launches using two frozen mod artifacts."""

import argparse
import csv
import hashlib
import json
import math
import os
from pathlib import Path
import random
import shutil
import statistics
import subprocess

ROOT = Path(__file__).resolve().parents[1]
METRICS = ("p50_ms", "p95_ms", "p99_ms", "p999_ms", "one_percent_low_fps", "point_one_percent_low_fps")
# Explicit common switches of the BA07 and universal builds. These use the same
# historical visual/culling choices irrespective of the selected JAR's defaults.
PROFILE = {
    "lossless_config_v1": True,
    "features": {
        name: name in {"item_backface_culling", "empty_cube_skip", "client_push_skip"}
        for name in (
            "entity_culling", "block_entity_culling", "particle_culling", "sign_text_culling",
            "sign_text_distance", "client_push_skip", "hologram_fast_path", "entity_budget", "hidden_entity_ticks",
            "dropped_item_lod", "particle_light_cache", "worker_priority", "server_governor",
            "item_backface_culling", "model_backface_culling", "empty_cube_skip", "locator_bar_merge",
            "locator_bar_limit", "distant_item_detail", "distant_animation_half_rate", "name_tag_distance",
            "idle_furnace", "map_color_updates",
        )
    },
    "disabled_particles": [],
}


def digest(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


def fixture_digest():
    records = {str(path.relative_to(ROOT)): digest(path)
               for directory in ("java", "resources")
               for path in sorted((ROOT / "src/neutral" / directory).rglob("*")) if path.is_file()}
    return hashlib.sha256(json.dumps(records, sort_keys=True).encode()).hexdigest()


def trial_profile(arm, feature):
    if feature is None:
        return PROFILE
    return {**PROFILE, "features": {**PROFILE["features"], feature: arm == "candidate"}}


def summarize_run(file, crowd_windows):
    with file.open(newline="") as stream:
        rows = list(csv.DictReader(stream))
    metadata = file.with_name("metadata.txt").read_text(encoding="utf-8").splitlines()
    if any(line.startswith("window.") and line.endswith(".at_sample_limit=true") for line in metadata):
        raise ValueError(f"window reached the sample limit in {file}")
    data = {}
    labels = {"empty": ["empty"], "crowd": [f"crowd-{i}" for i in range(1, crowd_windows + 1)]}
    for scene, scene_labels in labels.items():
        foreground = []
        fractions = []
        for label in scene_labels:
            window = {row["scope"]: row for row in rows if row["window"] == label}
            if window.keys() != {"all", "foreground"} or int(window["foreground"]["frames"]) < 1:
                raise ValueError(f"{label}: missing samples in {file}")
            total = float(window["all"]["duration_ms"])
            foreground_ms = float(window["foreground"]["duration_ms"])
            if not (0 < total and 0.9 * total <= foreground_ms <= total):
                raise ValueError(f"{label}: invalid foreground fraction in {file}")
            fractions.append(foreground_ms / total)
            foreground.append(window["foreground"])
        data[scene] = {metric: statistics.median(float(row[metric]) for row in foreground) for metric in METRICS}
        if not all(math.isfinite(value) and value > 0 for value in data[scene].values()):
            raise ValueError(f"{scene}: invalid measurements in {file}")
        data[scene]["minimum_foreground_fraction"] = min(fractions)
    return data


def paired_interval(ratios):
    if len(ratios) < 2:
        return None
    rng = random.Random(263)
    bootstrap = sorted(statistics.median(rng.choices(ratios, k=len(ratios))) for _ in range(10_000))
    return [bootstrap[249], bootstrap[9749]]


def write_report(destination, runs, target_pairs):
    result = {"completed_arms": len(runs), "pairs_required": target_pairs, "scenes": {}}
    pairs = sorted({pair for pair, _ in runs if (pair, "previous") in runs and (pair, "candidate") in runs})
    result["paired_launches"] = len(pairs)
    for scene in ("empty", "crowd"):
        metrics = {}
        for metric in METRICS:
            comparable = [(runs[pair, "previous"][scene][metric], runs[pair, "candidate"][scene][metric]) for pair in pairs]
            if not comparable or any(prev <= 0 for prev, _ in comparable):
                continue
            ratios = [(candidate / prev - 1) * 100 for prev, candidate in comparable]
            metrics[metric] = {
                "previous": statistics.median(prev for prev, _ in comparable),
                "candidate": statistics.median(candidate for _, candidate in comparable),
                "paired_median_change_percent": statistics.median(ratios),
                # Small pilot sets must not be used to claim a performance improvement.
                "bootstrap_95_percent": paired_interval(ratios) if len(pairs) >= 10 else None,
            }
        result["scenes"][scene] = metrics
    (destination / "comparison.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(result, indent=2))


def run_arm(destination, jar, pair, arm, args):
    stem = f"pair-{pair:02d}-{arm}"
    retries = sorted(destination.glob(stem + "-*"))
    for directory in retries:
        finished = directory / "completed.json"
        if finished.is_file():
            return json.loads(finished.read_text(encoding="utf-8")), False
    directory = destination / (stem + "-" + str(len(retries) + 1))
    config = directory / "config"
    config.mkdir(parents=True)
    profile = trial_profile(arm, args.feature)
    (config / "fellesoptimizations.json").write_text(json.dumps(profile, indent=2) + "\n", encoding="utf-8")
    # Explicit, fresh directories keep generated worlds, settings and results isolated.
    command = [
        str(ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")), "--offline", "runNeutralClientBench",
        f"-PneutralRunDir={directory}", f"-PneutralJar={jar}", f"-PneutralCount={args.count}",
        f"-PneutralSeconds={args.seconds}", f"-PneutralWindows={args.windows}",
        f"-PneutralWarmupTicks={args.warmup_ticks}", "--console=plain",
    ]
    if args.no_sodium:
        command.append("-PneutralNoSodium")
    if arm == "candidate" and args.candidate_vm_args:
        command.append(f"-PneutralExtraVmArgs={args.candidate_vm_args}")
    env = os.environ.copy()
    if args.java_home:
        env["JAVA_HOME"] = str(args.java_home.resolve())
    print(f"Launching {stem} in {directory.relative_to(ROOT)}", flush=True)
    with (directory / "launch.log").open("wb") as log:
        process = subprocess.run(command, cwd=ROOT, env=env, stdout=log, stderr=subprocess.STDOUT, check=False)
    if process.returncode:
        raise RuntimeError(f"{stem} exited {process.returncode}; see {directory / 'launch.log'}")
    summaries = list(directory.glob("neutral-result-*/summary.csv"))
    if len(summaries) != 1:
        raise RuntimeError(f"{stem} produced {len(summaries)} result summaries")
    stats = summarize_run(summaries[0], args.windows)
    (directory / "completed.json").write_text(json.dumps(stats, indent=2) + "\n", encoding="utf-8")
    return stats, True


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--previous", required=True, type=Path)
    parser.add_argument("--candidate", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--java-home", type=Path)
    parser.add_argument("--pairs", type=int, default=10)
    parser.add_argument("--count", type=int, default=128)
    parser.add_argument("--seconds", type=int, default=10)
    parser.add_argument("--windows", type=int, default=3)
    parser.add_argument("--warmup-ticks", type=int, default=120)
    parser.add_argument("--no-sodium", action="store_true")
    parser.add_argument("--feature", choices=PROFILE["features"],
                        help="Isolate one switch using identical JARs, off in previous and on in candidate")
    parser.add_argument("--candidate-vm-args", default=None,
                        help="Comma-separated JVM args passed only to the candidate arm (e.g. -Dfellesopt.gpuInstancedItems=true)")
    parser.add_argument("--max-new-launches", type=int, default=None, help="Stop after fresh launches, then resume with the same arguments.")
    args = parser.parse_args()
    destination = args.output.resolve()
    build = (ROOT / "build").resolve()
    if destination == build or not destination.is_relative_to(build):
        parser.error("--output must be an isolated directory under this checkout's build directory")
    if args.pairs < 1 or args.max_new_launches is not None and args.max_new_launches < 1:
        parser.error("launch limits must be positive")
    previous_hash = digest(args.previous)
    candidate_hash = digest(args.candidate)
    if args.feature is not None and previous_hash != candidate_hash:
        parser.error("--feature requires identical JARs so only the switch changes")
    destination.mkdir(parents=True, exist_ok=True)
    manifest = {
        "previous": previous_hash, "candidate": candidate_hash, "fixture": fixture_digest(),
        "runner": digest(Path(__file__)), "gradle": digest(ROOT / "build.gradle"),
        "count": args.count, "seconds": args.seconds, "windows": args.windows, "warmup_ticks": args.warmup_ticks,
        "no_sodium": args.no_sodium, "profile": PROFILE, "feature": args.feature,
        "candidate_vm_args": args.candidate_vm_args,
        "java_home": str(args.java_home.resolve()) if args.java_home else os.environ.get("JAVA_HOME"),
    }
    manifest_path = destination / "comparison-inputs.json"
    if manifest_path.exists():
        if json.loads(manifest_path.read_text(encoding="utf-8")) != manifest:
            parser.error("inputs changed; use a different --output")
    else:
        manifest_path.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    frozen = {}
    for arm, source in (("previous", args.previous), ("candidate", args.candidate)):
        jar = destination / f"{arm}.jar"
        if not jar.exists():
            shutil.copyfile(source, jar)
        if digest(jar) != manifest[arm]:
            parser.error(f"frozen {arm} JAR has an unexpected hash")
        frozen[arm] = jar

    runs = {}
    fresh = 0
    for pair in range(1, args.pairs + 1):
        order = ("previous", "candidate") if pair % 2 else ("candidate", "previous")
        for arm in order:
            stats, launched = run_arm(destination, frozen[arm], pair, arm, args)
            runs[pair, arm] = stats
            fresh += launched
            if args.max_new_launches is not None and fresh >= args.max_new_launches:
                write_report(destination, runs, args.pairs)
                return
    write_report(destination, runs, args.pairs)


if __name__ == "__main__":
    main()

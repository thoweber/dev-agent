#!/usr/bin/env python3
"""
parse_jacoco.py - Parse JaCoCo CSV coverage reports and enforce quality thresholds.

Usage:
    ./scripts/parse_jacoco.py
    ./scripts/parse_jacoco.py --fail-under-gates
    ./scripts/parse_jacoco.py --changed --uncovered-lines
    ./scripts/parse_jacoco.py --class HierarchicalMemoryStore
    ./scripts/parse_jacoco.py --class RemoteClientFactory --uncovered-lines
    ./scripts/parse_jacoco.py --threshold 95.0
    ./scripts/parse_jacoco.py --fail-under-line 95.0 --fail-under-branch 90.0
"""

import argparse
import csv
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Dict, List, Optional, Tuple


def parse_csv(csv_path: Path) -> List[Dict[str, str]]:
    if not csv_path.exists():
        print(f"Error: JaCoCo report file not found at: {csv_path}", file=sys.stderr)
        sys.exit(2)

    with csv_path.open(mode="r", encoding="utf-8") as f:
        reader = csv.DictReader(f)
        return list(reader)


def calculate_metrics(rows: List[Dict[str, str]]) -> Dict[str, Tuple[int, int]]:
    """Returns mapping of metric -> (covered, total)."""
    metrics = {
        "INSTRUCTION": (0, 0),
        "BRANCH": (0, 0),
        "LINE": (0, 0),
        "COMPLEXITY": (0, 0),
        "METHOD": (0, 0),
    }

    for row in rows:
        for m in metrics:
            missed = int(row.get(f"{m}_MISSED", 0))
            covered = int(row.get(f"{m}_COVERED", 0))
            curr_covered, curr_total = metrics[m]
            metrics[m] = (curr_covered + covered, curr_total + missed + covered)

    return metrics


def format_pct(covered: int, total: int) -> str:
    if total == 0:
        return "0.00%"
    return f"{(covered / total) * 100:.2f}%"


def print_class_summary(matching_rows: List[Dict[str, str]]) -> None:
    for r in matching_rows:
        pkg = r.get("PACKAGE", "")
        cls = r.get("CLASS", "")
        full_name = f"{pkg}.{cls}" if pkg else cls
        print("\n" + "=" * 80)
        print(f"                    JACOCO CLASS COVERAGE: {cls}")
        print("=" * 80)
        print(f"CLASS: {full_name}")
        print("-" * 80)
        print(f"{'METRIC':<16} {'COVERED':<12} {'TOTAL':<12} {'MISSED':<12} {'COVERAGE':<12}")
        print("-" * 80)
        for m in ["LINE", "BRANCH", "INSTRUCTION", "COMPLEXITY", "METHOD"]:
            cov = int(r.get(f"{m}_COVERED", 0))
            missed = int(r.get(f"{m}_MISSED", 0))
            tot = cov + missed
            pct = format_pct(cov, tot)
            print(f"{m:<16} {cov:<12} {tot:<12} {missed:<12} {pct:<12}")
        print("=" * 80)


def extract_uncovered_lines(xml_path: Path, class_filters: Optional[List[str]] = None) -> Dict[str, List[Tuple[int, int, int, int]]]:
    """Parse JaCoCo XML and return mapping of 'pkg/File.java' -> [(line_nr, mi, mb, cb), ...]."""
    if not xml_path.exists():
        print(f"Error: JaCoCo XML report file not found at: {xml_path}", file=sys.stderr)
        sys.exit(2)

    tree = ET.parse(xml_path)
    root = tree.getroot()
    normalized_filters = [f.strip().lower() for f in (class_filters or []) if f and f.strip()]
    results: Dict[str, List[Tuple[int, int, int, int]]] = {}

    for pkg_el in root.findall(".//package"):
        pkg_name = pkg_el.attrib.get("name", "").replace("/", ".")
        for sf_el in pkg_el.findall("sourcefile"):
            sf_name = sf_el.attrib.get("name", "")
            full_key = f"{pkg_name}.{sf_name}" if pkg_name else sf_name
            if normalized_filters:
                stem = sf_name[:-5] if sf_name.endswith(".java") else sf_name
                if not any(f in full_key.lower() or f in stem.lower() for f in normalized_filters):
                    continue
            uncovered: List[Tuple[int, int, int, int]] = []
            for line_el in sf_el.findall("line"):
                mi = int(line_el.attrib.get("mi", 0))
                mb = int(line_el.attrib.get("mb", 0))
                if mi > 0 or mb > 0:
                    nr = int(line_el.attrib.get("nr", 0))
                    cb = int(line_el.attrib.get("cb", 0))
                    uncovered.append((nr, mi, mb, cb))
            if uncovered:
                results[full_key] = uncovered
    return results


def _git_changed_files(base_ref: str) -> List[str]:
    changed: List[str] = []
    for cmd in (
        ["git", "diff", "--name-only", base_ref],
        ["git", "ls-files", "--others", "--exclude-standard"],
    ):
        proc = subprocess.run(cmd, capture_output=True, text=True, check=False)
        if proc.returncode == 0 and proc.stdout:
            changed.extend(line.strip() for line in proc.stdout.splitlines() if line.strip())
    return sorted(set(changed))


def detect_changed_classes(base_ref: str = "main") -> List[str]:
    prefix = "src/main/java/"
    classes: List[str] = []
    for rel_path in _git_changed_files(base_ref):
        normalized = rel_path.replace("\\", "/")
        if normalized.startswith(prefix) and normalized.endswith(".java"):
            fqn = normalized[len(prefix):-5].replace("/", ".")
            if fqn not in classes:
                classes.append(fqn)
    return classes


def find_per_class_gate_failures(
    rows: List[Dict[str, str]],
    min_class_line: float,
    min_class_branch: float,
    min_lines_for_gate: int = 25,
    min_branches_for_gate: int = 5,
) -> List[str]:
    failures: List[str] = []
    for r in rows:
        pkg = r.get("PACKAGE", "")
        cls = r.get("CLASS", "")
        full_name = f"{pkg}.{cls}" if pkg else cls
        if cls.endswith("Entity"):
            continue
        lc = int(r.get("LINE_COVERED", 0))
        lm = int(r.get("LINE_MISSED", 0))
        ltot = lc + lm
        if ltot >= min_lines_for_gate:
            lpct = (lc / ltot) * 100.0
            if lpct < min_class_line:
                failures.append(
                    f"Per-class line coverage for {full_name}: {lpct:.2f}% ({lc}/{ltot}) < required {min_class_line:.2f}%"
                )
        bc = int(r.get("BRANCH_COVERED", 0))
        bm = int(r.get("BRANCH_MISSED", 0))
        btot = bc + bm
        if btot >= min_branches_for_gate:
            bpct = (bc / btot) * 100.0
            if bpct < min_class_branch:
                failures.append(
                    f"Per-class condition/branch coverage for {full_name}: {bpct:.2f}% ({bc}/{btot}) < required {min_class_branch:.2f}%"
                )
    return failures


def print_uncovered_lines(uncovered_map: Dict[str, List[Tuple[int, int, int, int]]]) -> None:
    if not uncovered_map:
        print("\nNo uncovered lines or missed branches found for matching classes.")
        return
    print("\nUNCOVERED LINES / MISSED BRANCHES:")
    print("-" * 80)
    for source_key in sorted(uncovered_map):
        print(f"  {source_key}:")
        for nr, mi, mb, cb in uncovered_map[source_key]:
            print(f"    L{nr:<5} missed_inst={mi:<3} missed_branch={mb:<2} (covered_branch={cb})")
    print("-" * 80)


def main() -> None:
    parser = argparse.ArgumentParser(
        description="Parse and audit JaCoCo CSV coverage metrics against quality gates."
    )
    parser.add_argument(
        "-f",
        "--file",
        type=Path,
        default=Path("target/site/jacoco/jacoco.csv"),
        help="Path to jacoco.csv report (default: target/site/jacoco/jacoco.csv)",
    )
    parser.add_argument(
        "-c",
        "--class-name",
        "--class",
        dest="class_names",
        action="append",
        default=None,
        help="Filter and display detailed coverage for specific class(es) (repeatable; case-insensitive substring)",
    )
    parser.add_argument(
        "--xml",
        type=Path,
        default=None,
        help="Path to jacoco.xml report for --uncovered-lines (default: <csv_dir>/jacoco.xml)",
    )
    parser.add_argument(
        "--uncovered-lines",
        action="store_true",
        help="List exact line numbers with missed instructions or branches from jacoco.xml",
    )
    parser.add_argument(
        "-t",
        "--threshold",
        type=float,
        default=95.0,
        help="Flag individual classes with coverage below this percentage (default: 95.0)",
    )
    parser.add_argument(
        "--fail-under",
        type=float,
        default=None,
        help="Exit with non-zero exit code if overall instruction coverage is below this threshold",
    )
    parser.add_argument(
        "--fail-under-line",
        type=float,
        default=None,
        help="Exit with non-zero exit code if overall line coverage is below this threshold (target: >= 95.0%%)",
    )
    parser.add_argument(
        "--fail-under-branch",
        type=float,
        default=None,
        help="Exit with non-zero exit code if overall branch coverage is below this threshold (target: >= 90.0%%)",
    )
    parser.add_argument(
        "--fail-under-condition",
        type=float,
        default=None,
        help="Alias for --fail-under-branch (target: >= 90.0%%)",
    )
    parser.add_argument(
        "--fail-under-gates",
        action="store_true",
        help="Enforce global gates (Line >= 95.0%%, Branch >= 90.0%%) and per-class floors (Line >= 85.0%% for >=25 lines; Branch >= 80.0%% for >=5 branches)",
    )
    parser.add_argument(
        "--changed",
        action="store_true",
        help="Inspect coverage for modified/added src/main/java classes vs --base-ref",
    )
    parser.add_argument(
        "--base-ref",
        default="main",
        help="Git base ref used with --changed (default: main)",
    )
    parser.add_argument(
        "--min-class-line",
        type=float,
        default=None,
        help="Minimum per-class line coverage percentage for non-entity classes with >=25 lines",
    )
    parser.add_argument(
        "--min-class-branch",
        type=float,
        default=None,
        help="Minimum per-class condition/branch coverage percentage for non-entity classes with >=5 branches",
    )
    parser.add_argument(
        "-v",
        "--verbose",
        action="store_true",
        help="Print coverage details for all classes regardless of threshold",
    )

    args = parser.parse_args()

    # Handle composite quality gates flag and alias
    if args.fail_under_condition is not None and args.fail_under_branch is None:
        args.fail_under_branch = args.fail_under_condition

    if args.fail_under_gates:
        if args.fail_under_line is None:
            args.fail_under_line = 95.0
        if args.fail_under_branch is None:
            args.fail_under_branch = 90.0
        if args.min_class_line is None:
            args.min_class_line = 85.0
        if args.min_class_branch is None:
            args.min_class_branch = 80.0

    rows = parse_csv(args.file)
    if not rows:
        print("Warning: JaCoCo report is empty.", file=sys.stderr)
        if any(g is not None for g in [args.fail_under, args.fail_under_line, args.fail_under_branch, args.min_class_line, args.min_class_branch]):
            print("Error: Coverage is 0.00% (report empty), failing quality gates.", file=sys.stderr)
            sys.exit(1)
        sys.exit(0)

    # Class-specific inspection mode
    class_filters = [c.strip() for c in (args.class_names or []) if c and c.strip()]
    if args.changed:
        for changed_cls in detect_changed_classes(args.base_ref):
            if changed_cls not in class_filters:
                class_filters.append(changed_cls)
    if class_filters:
        matching = [
            r for r in rows
            if any(
                t.lower() in r.get("CLASS", "").lower()
                or t.lower() in f"{r.get('PACKAGE', '')}.{r.get('CLASS', '')}".lower()
                for t in class_filters
            )
        ]
        if matching:
            print_class_summary(matching)
        else:
            print(f"\nNo classes found matching pattern(s): {', '.join(class_filters)}", file=sys.stderr)
            if not args.fail_under_gates and args.fail_under is None and args.fail_under_line is None and args.fail_under_branch is None:
                sys.exit(1)

    if args.uncovered_lines:
        xml_path = args.xml if args.xml is not None else args.file.parent / "jacoco.xml"
        uncovered = extract_uncovered_lines(xml_path, class_filters)
        print_uncovered_lines(uncovered)

    metrics = calculate_metrics(rows)
    cov_inst, tot_inst = metrics["INSTRUCTION"]
    cov_line, tot_line = metrics["LINE"]
    cov_branch, tot_branch = metrics["BRANCH"]

    if tot_inst == 0:
        print("Warning: JaCoCo report contains 0 measured instructions.", file=sys.stderr)
        if any(g is not None for g in [args.fail_under, args.fail_under_line, args.fail_under_branch]):
            print("Error: Coverage is 0.00% (0 total instructions), failing quality gates.", file=sys.stderr)
            sys.exit(1)
        sys.exit(0)

    print("=" * 80)
    print("                        JACOCO CODE COVERAGE SUMMARY")
    print("=" * 80)
    print(f"{'METRIC':<16} {'COVERED':<12} {'TOTAL':<12} {'COVERAGE':<12} {'GATE STATUS':<24}")
    print("-" * 80)
    for name, (cov, tot) in metrics.items():
        pct_val = (cov / tot * 100) if tot > 0 else 0.0
        pct_str = format_pct(cov, tot)
        gate_status = "-"
        if name == "LINE" and args.fail_under_line is not None:
            passed = pct_val >= args.fail_under_line
            gate_status = f">= {args.fail_under_line:.1f}% [{'PASSED' if passed else 'FAILED'}]"
        elif name == "BRANCH" and args.fail_under_branch is not None:
            passed = pct_val >= args.fail_under_branch
            gate_status = f">= {args.fail_under_branch:.1f}% [{'PASSED' if passed else 'FAILED'}]"
        elif name == "INSTRUCTION" and args.fail_under is not None:
            passed = pct_val >= args.fail_under
            gate_status = f">= {args.fail_under:.1f}% [{'PASSED' if passed else 'FAILED'}]"
        print(f"{name:<16} {cov:<12} {tot:<12} {pct_str:<12} {gate_status:<24}")
    print("=" * 80)

    overall_inst_pct = (cov_inst / tot_inst * 100) if tot_inst > 0 else 0.0
    overall_line_pct = (cov_line / tot_line * 100) if tot_line > 0 else 0.0
    overall_branch_pct = (cov_branch / tot_branch * 100) if tot_branch > 0 else 0.0

    # Only show overall deficit tables when not in single class inspection mode
    if not class_filters:
        flagged_classes = []
        for r in rows:
            pkg = r.get("PACKAGE", "")
            cls = r.get("CLASS", "")
            full_name = f"{pkg}.{cls}" if pkg else cls

            c = int(r.get("INSTRUCTION_COVERED", 0))
            m = int(r.get("INSTRUCTION_MISSED", 0))
            tot = c + m
            pct = (c / tot * 100) if tot > 0 else 100.0

            if args.verbose or pct < args.threshold:
                flagged_classes.append((full_name, pct, c, tot, m))

        if flagged_classes:
            header_title = "ALL CLASSES" if args.verbose else f"CLASSES BELOW {args.threshold:.1f}% INSTRUCTION THRESHOLD"
            print(f"\n{header_title}:")
            print("-" * 85)
            print(f"{'CLASS':<52} {'COVERAGE':<10} {'COVERED/TOTAL':<14} {'MISSED':<8}")
            print("-" * 85)
            for name, pct, c, tot, m in sorted(flagged_classes, key=lambda x: x[1]):
                print(f"{name:<52} {pct:>6.1f}%    {f'{c}/{tot}':<14} {m:<8}")
            print("-" * 85)
        else:
            print(f"\nAll classes satisfy the {args.threshold:.1f}% instruction coverage threshold!")

        branch_deficit_classes = []
        for r in rows:
            pkg = r.get("PACKAGE", "")
            cls = r.get("CLASS", "")
            full_name = f"{pkg}.{cls}" if pkg else cls

            bc = int(r.get("BRANCH_COVERED", 0))
            bm = int(r.get("BRANCH_MISSED", 0))
            btot = bc + bm
            bpct = (bc / btot * 100) if btot > 0 else 100.0

            target_branch = args.fail_under_branch if args.fail_under_branch is not None else 90.0
            if btot > 0 and (args.verbose or bpct < target_branch):
                branch_deficit_classes.append((full_name, bpct, bc, btot, bm))

        if branch_deficit_classes:
            target_branch = args.fail_under_branch if args.fail_under_branch is not None else 90.0
            print(f"\nCLASSES BELOW {target_branch:.1f}% CONDITION / BRANCH THRESHOLD:")
            print("-" * 85)
            print(f"{'CLASS':<52} {'COVERAGE':<10} {'COVERED/TOTAL':<14} {'MISSED':<8}")
            print("-" * 85)
            for name, pct, c, tot, m in sorted(branch_deficit_classes, key=lambda x: x[1]):
                print(f"{name:<52} {pct:>6.1f}%    {f'{c}/{tot}':<14} {m:<8}")
            print("-" * 85)

    gate_failures = []
    gate_passes = []

    if args.fail_under is not None:
        if overall_inst_pct < args.fail_under:
            gate_failures.append(f"Instruction coverage {overall_inst_pct:.2f}% < required threshold {args.fail_under:.2f}%")
        else:
            gate_passes.append(f"Instruction coverage {overall_inst_pct:.2f}% >= required threshold {args.fail_under:.2f}%")

    if args.fail_under_line is not None:
        if overall_line_pct < args.fail_under_line:
            gate_failures.append(f"Line coverage {overall_line_pct:.2f}% < required quality gate {args.fail_under_line:.2f}%")
        else:
            gate_passes.append(f"Line coverage {overall_line_pct:.2f}% >= required quality gate {args.fail_under_line:.2f}%")

    if args.fail_under_branch is not None:
        if overall_branch_pct < args.fail_under_branch:
            gate_failures.append(f"Condition/Branch coverage {overall_branch_pct:.2f}% < required quality gate {args.fail_under_branch:.2f}%")
        else:
            gate_passes.append(f"Condition/Branch coverage {overall_branch_pct:.2f}% >= required quality gate {args.fail_under_branch:.2f}%")

    if args.min_class_line is not None or args.min_class_branch is not None:
        class_line_target = args.min_class_line if args.min_class_line is not None else 0.0
        class_branch_target = args.min_class_branch if args.min_class_branch is not None else 0.0
        per_class_failures = find_per_class_gate_failures(rows, class_line_target, class_branch_target)
        if per_class_failures:
            gate_failures.extend(per_class_failures)
        else:
            gate_passes.append(
                f"Per-class floors satisfied (Line >= {class_line_target:.1f}% for >=25 lines; Condition/Branch >= {class_branch_target:.1f}% for >=5 branches)"
            )

    if gate_passes:
        print("\nQUALITY GATE CHECKS PASSED:")
        for p in gate_passes:
            print(f"  ✓ {p}")

    if gate_failures:
        print("\nQUALITY GATE ENFORCEMENT FAILED:", file=sys.stderr)
        for f in gate_failures:
            print(f"  ✗ {f}", file=sys.stderr)
        sys.exit(1)


if __name__ == "__main__":
    main()

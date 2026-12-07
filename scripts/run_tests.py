"""Run the edge-case suites against an isolated Compose project."""
import argparse
from pathlib import Path
import subprocess
import sys
from uuid import uuid4


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("suite", nargs="?", choices=("all", "backend", "browser"), default="all")
    suite = parser.parse_args().suite
    services = {"backend": "backend-tests", "browser": "browser-tests"}
    selected = services.values() if suite == "all" else [services[suite]]
    root = Path(__file__).resolve().parents[1]
    project = f"student-tests-{uuid4().hex[:12]}"
    compose = ["docker", "compose", "--project-name", project, "--file", str(root / "compose.test.yaml")]
    failed = []
    try:
        for service in selected:
            print(f"\nRunning {service}", flush=True)
            result = subprocess.run([*compose, "run", "--build", "--rm", service], cwd=root)
            if result.returncode:
                failed.append(service)
    finally:
        cleanup = subprocess.run([*compose, "down", "--volumes", "--rmi", "local"], cwd=root)
        if cleanup.returncode:
            failed.append("test environment cleanup")
    if failed:
        print("Failed: " + ", ".join(failed), file=sys.stderr)
        return 1
    print("\nAll selected test suites passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())

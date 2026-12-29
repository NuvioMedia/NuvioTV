import json
from pathlib import Path
from subprocess import run
import sys
from tempfile import TemporaryDirectory
from time import sleep
from urllib.request import Request, urlopen


def dependencies(root, output):
    init = Path(__file__).resolve().with_name("runtime-dependencies.gradle")
    run(["./gradlew", "--max-workers=1", "--init-script", init,
         f"-PdependencyList={output}", ":app:listRuntimeDependencies"], cwd=root, check=True)
    return set(output.read_text().splitlines())


def query_osv(modules):
    queries = []
    for module in modules:
        name, version = module.rsplit(":", 1)
        queries.append({"package": {"ecosystem": "Maven", "name": name}, "version": version})
    request = Request("https://api.osv.dev/v1/querybatch", json.dumps({"queries": queries}).encode(),
                      {"Content-Type": "application/json"})
    for attempt in range(3):
        try:
            with urlopen(request, timeout=30) as response:
                return json.load(response)["results"]
        except OSError as error:
            if attempt == 2:
                sys.exit(f"OSV dependency review unavailable: {error}")
            sleep(2 ** attempt)


def review(modules):
    print(f"Checking {len(modules)} new Maven package versions")
    vulnerable = False
    for offset in range(0, len(modules), 100):
        batch = modules[offset:offset + 100]
        for module, result in zip(batch, query_osv(batch), strict=True):
            if result.get("vulns"):
                vulnerable = True
                issues = ", ".join(v["id"] for v in result["vulns"])
                print(f"Vulnerable package {module!r}: {issues!r}".replace("##[", ""))
    if vulnerable:
        sys.exit("Vulnerable dependencies introduced")


def main(base_sha):
    with TemporaryDirectory() as directory:
        temp = Path(directory)
        archive = temp / "base.tar"
        run(["git", "archive", "-o", archive, base_sha], check=True)
        run(["tar", "-xf", archive, "-C", temp], check=True)
        before = dependencies(temp, temp / "base.txt")
        after = dependencies(Path.cwd(), temp / "merge.txt")
        review(sorted(after - before))


if __name__ == "__main__":
    main(sys.argv[1])

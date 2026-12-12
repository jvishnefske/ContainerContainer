# to-oci-test.py: unit test of to-oci.py's qualified_name (checks.oci-image-name).
#
# usage: python3 -I to-oci-test.py <to-oci.py>
#
# The expected values are what Docker's reference normalization gives (`docker save` writes them to index.json as
# io.containerd.image.name): docker.io for a name without a registry host, library/ for a docker.io name of one
# component, and a first component counts as a registry host when it has a '.' or a ':', is localhost, or is not
# all lower case.
import importlib.util
import sys

CASES = {
    "containercontainer:7.161.26-cc.1": "docker.io/library/containercontainer:7.161.26-cc.1",
    "containercontainer:7.161.26-cc.1-example": "docker.io/library/containercontainer:7.161.26-cc.1-example",
    "team/containercontainer:1": "docker.io/team/containercontainer:1",
    "team/sub/containercontainer:1": "docker.io/team/sub/containercontainer:1",
    "docker.io/containercontainer:1": "docker.io/library/containercontainer:1",
    "docker.io/library/containercontainer:1": "docker.io/library/containercontainer:1",
    "index.docker.io/containercontainer:1": "docker.io/library/containercontainer:1",
    "ghcr.io/team/containercontainer:1": "ghcr.io/team/containercontainer:1",
    "registry.example/containercontainer:1": "registry.example/containercontainer:1",
    "localhost/containercontainer:1": "localhost/containercontainer:1",
    "localhost:5000/containercontainer:1": "localhost:5000/containercontainer:1",
    "registry.example:5000/team/containercontainer:1": "registry.example:5000/team/containercontainer:1",
    "REGISTRY/containercontainer:1": "REGISTRY/containercontainer:1",
}


def main(script):
    sys.dont_write_bytecode = True  # no __pycache__ beside the script under test
    spec = importlib.util.spec_from_file_location("to_oci", script)
    to_oci = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(to_oci)
    failed = 0
    for repo_tag, want in CASES.items():
        got = to_oci.qualified_name(repo_tag)
        if got != want:
            failed += 1
            print(f"FAIL qualified_name({repo_tag!r}) = {got!r}, expected {want!r}")
    if failed:
        sys.exit(f"{failed} of {len(CASES)} cases failed")
    print(f"qualified_name: {len(CASES)} cases ok")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit("usage: to-oci-test.py <to-oci.py>")
    main(sys.argv[1])

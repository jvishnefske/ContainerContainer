# slim-webapp.py: turn the exploded fork WAR into the two webapp trees of the minimal image.
#
# usage: python3 -I slim-webapp.py <exploded-war> <rules.json> <fork-out> <third-party-out>
#
#   <fork-out>/          the webapp docBase: WEB-INF/web.xml and WEB-INF/lib/<the fork's own jars>
#   <third-party-out>/   every other WEB-INF/lib jar (mounted at /WEB-INF/lib by the Tomcat context)
# Anything in WEB-INF/lib that is not a jar (the WAR has a bc/ directory of readme files for the BouncyCastle
# flavour switch, which the image does not use) is left out.
#
# rules.json (written by nix/image/webapp.nix):
#   forkJar      {prefix, suffix}: a jar whose name starts with prefix and ends with suffix is one of the fork's
#                own jars; they go to <fork-out>
#   drop         jar file names left out of the image; each must exist in the WAR, so a stale rule fails
#   uiJar        the jar whose web UI static assets are stripped
#   uiPrefixes   entry name prefixes removed from uiJar (the Angular UI, images and micro-frontends)
#   nativeKeep   {dirs, suffixes}: a native library entry (.so .dll .dylib .jnilib .a) is kept only if it is under
#                one of dirs (at the start of the name or after a '/') or its name ends with one of suffixes
#
# The rules are plain strings matched with startswith/endswith/in, never compiled as regular expressions.
#
# Every path argument must resolve inside /nix/store or the working directory (the build sandbox); anything else
# is refused, so a stray argument cannot make the script read or write elsewhere.
#
# Every other jar is rewritten with the same entries in the same order but STORED (uncompressed), so the zstd
# layer compression sees the raw class files and compresses them far better than deflate-inside-zstd. Entry
# names, timestamps and attributes are kept; nothing depends on the time of the build. Signed jars (META-INF/*.SF)
# are copied byte for byte, since their signatures cover the entries that are present.
#
# Prints one line per changed jar to stdout, for the build log.
import json
import os
import re
import shutil
import sys
import zipfile

NATIVE = re.compile(r"\.(so|dll|dylib|jnilib|a)$")
SIGNATURE = re.compile(r"^META-INF/[^/]+\.(SF|RSA|DSA|EC)$")
NIX_STORE = "/nix/store"


def confined(path):
    """path resolved, if it lies inside /nix/store or the working directory; exits otherwise."""
    full = os.path.realpath(path)
    build = os.path.realpath(os.getcwd())
    if not (full.startswith(NIX_STORE + os.sep) or full.startswith(build + os.sep)):
        sys.exit(f"refusing {path!r}: {full} is outside {NIX_STORE} and {build}")
    return full


def is_fork_jar(name, fork_jar):
    prefix, suffix = fork_jar["prefix"], fork_jar["suffix"]
    return len(name) >= len(prefix) + len(suffix) and name.startswith(prefix) and name.endswith(suffix)


def native_kept(name, native_keep):
    in_dir = any(name.startswith(d) or ("/" + d) in name for d in native_keep["dirs"])
    return in_dir or any(name.endswith(s) for s in native_keep["suffixes"])


def is_signed(names):
    return any(SIGNATURE.match(n) for n in names)


def keep_entry(name, ui_prefixes, native_keep):
    if any(name.startswith(p) for p in ui_prefixes):
        return False
    if NATIVE.search(name) and not native_kept(name, native_keep):
        return False
    return True


def rewrite(src, dst, ui_prefixes, native_keep):
    """Write dst with the kept entries of src, all STORED. Returns (entries dropped, bytes dropped)."""
    dropped = dropped_bytes = 0
    with zipfile.ZipFile(src) as zin, zipfile.ZipFile(dst, "w", zipfile.ZIP_STORED) as zout:
        for info in zin.infolist():
            if not keep_entry(info.filename, ui_prefixes, native_keep):
                dropped += 1
                dropped_bytes += info.file_size
                continue
            out = zipfile.ZipInfo(info.filename, info.date_time)
            out.external_attr = info.external_attr
            out.create_system = 3
            out.compress_type = zipfile.ZIP_STORED
            zout.writestr(out, zin.read(info))
    return dropped, dropped_bytes


def copy_or_rewrite(src, dst, jar, rules, native_keep):
    """copies a signed jar unchanged, otherwise writes it slimmed."""
    with zipfile.ZipFile(src) as z:
        signed = is_signed(z.namelist())
    if signed:
        shutil.copyfile(src, dst)
        print(f"signed, copied unchanged: {jar}")
        return
    prefixes = rules["uiPrefixes"] if jar == rules["uiJar"] else []
    n, size = rewrite(src, dst, prefixes, native_keep)
    if n:
        print(f"stripped {n} entries ({size // 1024} KiB) from {jar}")


def check_rules(rules, drop, jars):
    """exits when the drop rules or the UI jar name a jar the WAR does not have."""
    missing = sorted(drop - set(jars))
    if missing:
        sys.exit(f"drop rules name jars the WAR does not have: {missing}")
    if rules["uiJar"] not in jars:
        sys.exit(f"no UI jar {rules['uiJar']} in the WAR")


def main(war, rules_file, fork_out, third_out):
    war, rules_file, fork_out, third_out = (confined(p) for p in (war, rules_file, fork_out, third_out))
    with open(rules_file) as f:
        rules = json.load(f)
    fork_jar = rules["forkJar"]
    drop = set(rules["drop"])
    native_keep = rules["nativeKeep"]
    lib = os.path.join(war, "WEB-INF", "lib")
    jars = sorted(n for n in os.listdir(lib) if n.endswith(".jar") and os.path.isfile(os.path.join(lib, n)))
    for other in sorted(set(os.listdir(lib)) - set(jars)):
        print(f"left out (not a jar): WEB-INF/lib/{other}")

    check_rules(rules, drop, jars)

    os.makedirs(os.path.join(fork_out, "WEB-INF", "lib"))
    os.makedirs(third_out)
    shutil.copyfile(os.path.join(war, "WEB-INF", "web.xml"), os.path.join(fork_out, "WEB-INF", "web.xml"))

    forks = 0
    for jar in jars:
        if jar in drop:
            print(f"dropped {jar}")
            continue
        src = os.path.join(lib, jar)
        is_fork = is_fork_jar(jar, fork_jar)
        forks += is_fork
        dst = os.path.join(fork_out, "WEB-INF", "lib", jar) if is_fork else os.path.join(third_out, jar)
        copy_or_rewrite(src, dst, jar, rules, native_keep)
    if forks == 0:
        sys.exit("no fork jars matched forkJar")


if __name__ == "__main__":
    if len(sys.argv) != 5:
        sys.exit("usage: slim-webapp.py <exploded-war> <rules.json> <fork-out> <third-party-out>")
    main(*sys.argv[1:])

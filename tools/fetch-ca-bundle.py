"""Fetches the CA bundle this app installs into the guest.

The Ubuntu base image carries the archive keyring but no certificate authorities, so every
https:// request from inside the guest fails until one is provided. Installing
`ca-certificates` with apt is not possible, because apt is the thing that needs working TLS.

The bundle is taken from the official `ca-certificates` package that Ubuntu 24.04 (noble) ships, so
it is the same set of authorities the distribution itself trusts.

Run from the repo root:  py -3 tools/fetch-ca-bundle.py
"""
import gzip
import io
import lzma
import os
import subprocess
import sys
import tarfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS = os.path.join(ROOT, "app", "src", "main", "assets")
WORK = os.path.join(ROOT, ".work")

# The package is located through the Packages index rather than the pool directory listing.
# Mirrors are free to disable directory indexes (returning 403 for the listing) while still
# serving the files, and archive.ubuntu.com does exactly that for some cloud egress, which is
# what broke the CI build. The Azure mirror comes first because GitHub-hosted runners run in
# Azure; the others are fallbacks. Only Ubuntu 24.04 suites are consulted, so the bundle matches
# the release the guest is based on instead of whatever newest release the pool also carries.
MIRRORS = (
    "http://azure.archive.ubuntu.com/ubuntu",
    "http://archive.ubuntu.com/ubuntu",
    "http://security.ubuntu.com/ubuntu",
)
SUITES = ("noble-updates", "noble-security", "noble")
PACKAGES = "dists/{}/main/binary-amd64/Packages.gz"

CURL = ["curl", "-fsSL", "--retry", "3", "--retry-delay", "2"]


def curl(url, **kwargs):
    return subprocess.run(CURL + ["--max-time", "120", url], capture_output=True, check=True,
                          **kwargs).stdout


def newest_deb():
    """Finds the newest ca-certificates .deb for Ubuntu 24.04, and where to download it."""
    found = []
    errors = []
    for mirror in MIRRORS:
        for suite in SUITES:
            url = f"{mirror}/{PACKAGES.format(suite)}"
            try:
                text = gzip.decompress(curl(url)).decode("utf-8", "replace")
            except (subprocess.CalledProcessError, OSError) as exc:
                errors.append(f"{url}: {exc}")
                continue
            for stanza in text.split("\n\n"):
                fields = {}
                for line in stanza.splitlines():
                    key, sep, value = line.partition(": ")
                    if sep:
                        fields[key] = value
                filename = fields.get("Filename")
                if fields.get("Package") != "ca-certificates" or not filename:
                    continue
                found.append((fields.get("Version", ""), filename, mirror))
        if found:
            break
    if not found:
        raise SystemExit("no ca-certificates package found; tried:\n  " + "\n  ".join(errors))
    # These versions are date based, so text order matches release order.
    found.sort(key=lambda item: item[0])
    _version, filename, mirror = found[-1]
    return os.path.basename(filename), f"{mirror}/{filename}"


def ar_members(path):
    with open(path, "rb") as handle:
        if handle.read(8) != b"!<arch>\n":
            raise SystemExit("not an ar archive: " + path)
        while True:
            header = handle.read(60)
            if len(header) < 60:
                return
            name = header[0:16].decode("ascii", "replace").strip().rstrip("/")
            size = int(header[48:58].decode("ascii").strip())
            data = handle.read(size)
            if size % 2:
                handle.read(1)
            yield name, data


def data_tar(deb):
    for name, data in ar_members(deb):
        if name.startswith("data.tar"):
            if name.endswith(".xz"):
                return lzma.decompress(data)
            if name.endswith(".gz"):
                return gzip.decompress(data)
            if name.endswith(".zst"):
                # Python 3.14 has zstd in the standard library; older versions need the `zstandard`
                # package, which is worth avoiding as a build dependency.
                try:
                    from compression import zstd
                    return zstd.decompress(data)
                except ImportError:
                    try:
                        import zstandard as zstd
                    except ImportError:
                        raise SystemExit(
                            "unpacking data.tar.zst needs Python 3.14+ or `pip install zstandard`"
                        )
                    # dpkg-deb does not record the uncompressed size in the frame header, and
                    # zstandard's one-shot decompress() refuses such frames; the streaming
                    # decompressor reads them. (The standard library's decompress() does not
                    # have that restriction.)
                    with zstd.ZstdDecompressor().stream_reader(io.BytesIO(data)) as reader:
                        return reader.read()
            return data
    raise SystemExit("no data.tar in " + deb)


def main():
    os.makedirs(ASSETS, exist_ok=True)
    os.makedirs(WORK, exist_ok=True)

    deb_name, deb_url = newest_deb()
    deb = os.path.join(WORK, deb_name)
    if not os.path.isfile(deb):
        print("downloading", deb_name)
        subprocess.run(CURL + ["--max-time", "300", "-o", deb, deb_url], check=True)

    # The package carries one PEM per authority under /usr/share/ca-certificates/mozilla, not a
    # concatenated bundle, so the bundle is assembled here the same way update-ca-certificates
    # would. Authorities only; the local ones are for private infrastructure.
    authorities = []
    with tarfile.open(fileobj=io.BytesIO(data_tar(deb))) as tf:
        for member in tf.getmembers():
            if not member.isfile():
                continue
            if "/mozilla/" in member.name and member.name.endswith(".crt"):
                authorities.append((member.name, tf.extractfile(member).read()))

    if not authorities:
        raise SystemExit("no certificates found inside " + deb_name)

    authorities.sort(key=lambda pair: pair[0])
    out = os.path.join(ASSETS, "ca-certificates.crt")
    with open(out, "wb") as handle:
        for _name, pem in authorities:
            handle.write(pem if pem.endswith(b"\n") else pem + b"\n")

    size = os.path.getsize(out)
    print(f"{deb_name} -> assets/ca-certificates.crt "
          f"({size} bytes, {len(authorities)} authorities)")


if __name__ == "__main__":
    sys.exit(main())

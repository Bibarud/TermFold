"""Fetches the CA bundle this app installs into the guest.

The Debian base image carries the archive keyring but no certificate authorities, so every
https:// request from inside the guest fails until one is provided. Installing
`ca-certificates` with apt is not possible, because apt is the thing that needs working TLS.

The bundle is extracted from a pinned Ubuntu ca-certificates package.

Run from the repo root:  py -3 tools/fetch-ca-bundle.py
"""
import io
import lzma
import os
import hashlib
import subprocess
import sys
import tarfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS = os.path.join(ROOT, "app", "src", "main", "assets")
WORK = os.path.join(ROOT, ".work")

POOL = "https://archive.ubuntu.com/ubuntu/pool/main/c/ca-certificates/"
PACKAGE = "ca-certificates_20261130ubuntu1_all.deb"
SHA256 = "770779bb8ffbaf0c552afcbbbca7d34a6967fda459e9972e797022fe8081df05"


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
                import gzip
                return gzip.decompress(data)
            if name.endswith(".zst"):
                # Python 3.14 has zstd in the standard library; older versions need the `zstandard`
                # package, which is worth avoiding as a build dependency.
                try:
                    from compression import zstd
                except ImportError:
                    try:
                        import zstandard as zstd
                    except ImportError:
                        raise SystemExit(
                            "unpacking data.tar.zst needs Python 3.14+ or `pip install zstandard`"
                        )
                return zstd.decompress(data)
            return data
    raise SystemExit("no data.tar in " + deb)


def main():
    os.makedirs(ASSETS, exist_ok=True)
    os.makedirs(WORK, exist_ok=True)

    deb_name = PACKAGE
    deb = os.path.join(WORK, deb_name)
    if not os.path.isfile(deb):
        print("downloading", deb_name)
        subprocess.run(["curl", "-fsSL", "--max-time", "300", "-o", deb, POOL + deb_name],
                       check=True)

    with open(deb, "rb") as package:
        if hashlib.sha256(package.read()).hexdigest() != SHA256:
            raise SystemExit("Unexpected certificate package digest: " + deb)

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

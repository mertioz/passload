"""Build the offline x86_64 installer from a trusted Passload release archive."""
import argparse
import hashlib
from pathlib import Path
import platform
import subprocess
import tarfile
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
NAME = "passload-linux-x64.tar.gz"
DEFAULT = ROOT / "artifacts/release-1.7.4/ci/passload-linux-x64" / NAME
DIGEST = "c17b4a23cffedc5d1713a8d048dd98bc71aba74407e704568c0e84940ba29041"


def build(archive, output, digest):
    if platform.machine() != "x86_64":
        raise RuntimeError("La construction exige Linux x86_64.")
    output.parent.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as tmp, archive.open("rb") as source:
        if digest and hashlib.file_digest(source, "sha256").hexdigest() != digest:
            raise ValueError("Empreinte de l’archive différente de celle de la publication.")
        source.seek(0)
        exe = Path(tmp) / "installer"
        subprocess.run(["cc", "-Os", "-s", "-Wall", "-Wextra", str(HERE / "bootstrap.c"),
                        "-o", str(exe)], check=True)
        with tarfile.open(fileobj=source, mode="r:gz") as tar, zipfile.ZipFile(exe, "a") as out:
            out.write(HERE / "install.py", "__main__.py")
            out.write(HERE / "gui.py", "gui.py")
            out.write(HERE.parent / "unix/site.aymen.Passload.png", "icon.png")
            for name in ("passload", "LICENSE", "NOTICE", "third-party/DotNet-MIT.txt",
                         "third-party/DotNet-Notices.txt", "third-party/Mono.Nat-MIT.txt",
                         "third-party/QRCoder-MIT.txt", "third-party/ASP.NET-Notices.txt"):
                member = tar.getmember(name)
                if not member.isfile():
                    raise ValueError(name)
                data = tar.extractfile(member).read()
                if name == "passload":
                    out.writestr("sha256", hashlib.sha256(data).hexdigest())
                out.writestr(name, data)
        exe.chmod(0o755)
        exe.replace(output)
    print(output)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--archive", type=Path, help="Archive issue de la compilation locale")
    parser.add_argument("--output", type=Path, default=ROOT / "Installer-Passload-CachyOS.run")
    args = parser.parse_args()
    build(args.archive or DEFAULT, args.output, None if args.archive else DIGEST)

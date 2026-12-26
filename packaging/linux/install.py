"""User installation, also included as the entry point of the executable zip."""
import fcntl
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import shutil
import time
import subprocess
import sys
import tempfile
import urllib.request
import zipfile

DATA = Path(os.getenv("XDG_DATA_HOME") or Path.home() / ".local/share")
CONFIG = Path(os.getenv("XDG_CONFIG_HOME") or Path.home() / ".config")
APP = DATA / "passload-cachyos"
ENGINE = APP / "passload"
UI_VERSION = APP / "desktop-version"
# Keep the 1.7.4 directory and timer names during migration.
ARCH = {"x86_64": "x64", "aarch64": "arm64"}[platform.machine()]
ASSET = f"passload-linux-{ARCH}.run"
WATCH = CONFIG / "autostart/passload-linux-update.desktop"
STARTUP = CONFIG / "autostart/site.aymen.Passload.Desktop.desktop"
REPO = "mertioz/passload"
DESKTOP = DATA / "applications/site.aymen.Passload.CachyOS.desktop"
UNITS = CONFIG / "systemd/user"
SERVICE = UNITS / "passload-cachyos-update.service"
TIMER = SERVICE.with_suffix(".timer")
ICON = APP / "icon.png"
LINK = Path.home() / ".local/bin/passload"


def write(path, data, mode=0o644):
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as handle:
        temp = Path(handle.name)
        try:
            handle.write(data)
            handle.close()
            temp.chmod(mode)
            temp.replace(path)
        finally:
            temp.unlink(missing_ok=True)


def version(executable):
    result = subprocess.check_output([executable, "--version"], text=True, timeout=15)
    return tuple(map(int, result.strip().split(".")))


def desktop_version():
    try:
        return tuple(map(int, UI_VERSION.read_text().strip().split(".")))
    except (OSError, ValueError):
        return ()


def fetch(url):
    request = urllib.request.Request(url, headers={"User-Agent": "Passload-CachyOS"})
    return urllib.request.urlopen(request, timeout=30)


def update():
    with fetch(f"https://api.github.com/repos/{REPO}/releases?per_page=30") as response:
        releases = json.loads(response.read(4 * 1024 * 1024))
    candidates = []
    for entry in releases:
        match = re.fullmatch(r"(linux-)?v([0-9]+\.[0-9]+\.[0-9]+)", entry["tag_name"])
        if match and not entry.get("draft") and not entry.get("prerelease"):
            candidates.append((tuple(map(int, match[2].split("."))), entry))
    latest, release = max(candidates, key=lambda item: item[0])
    tag = release["tag_name"]
    engine = version(ENGINE)
    if latest <= min(desktop_version(), engine):
        return
    asset = next((a for a in release["assets"] if a["name"] == ASSET), None)
    if not asset:
        # Older releases only ship the .tar.gz handled by the engine.
        if latest > engine:
            subprocess.run([ENGINE, "--check-update"], check=True)
        return
    size = asset["size"]
    if not 0 < size <= 256 * 1024 * 1024:
        raise ValueError("Taille de mise à jour incorrecte.")
    url = f"https://github.com/{REPO}/releases/download/{tag}/{ASSET}"
    with tempfile.TemporaryFile(dir=APP) as download:
        digest = hashlib.sha256()
        with fetch(url) as response:
            while chunk := response.read(1024 * 1024):
                if download.tell() + len(chunk) > size:
                    raise ValueError("Taille de téléchargement incorrecte.")
                download.write(chunk)
                digest.update(chunk)
        if download.tell() != size or asset.get("digest") != "sha256:" + digest.hexdigest():
            raise ValueError("Échec du contrôle SHA-256 de la mise à jour.")
        with zipfile.ZipFile(download) as package:
            install(package, expected=latest)


def desktop_arg(path):
    value = str(path).replace("%", "%%")
    for char in ('\\', '"', '$', '`'):
        value = value.replace(char, '\\' + char)
    return '"' + value.replace('\\', '\\\\') + '"'


def systemctl(*args):
    result = subprocess.run(["systemctl", "--user", *args], text=True,
                            capture_output=True, timeout=20)
    if result.returncode:
        raise RuntimeError(result.stderr.strip() or "Service systemd utilisateur indisponible.")


def register():
    command = desktop_arg(ENGINE) + " --desktop"
    write(DESKTOP, f"""[Desktop Entry]
Type=Application
Name=Passload
Comment=Partager et recevoir des fichiers par lien temporaire
Exec={command} %F
Icon={ICON}
Terminal=false
Categories=Network;FileTransfer;
Actions=Remove;

[Desktop Action Remove]
Name=Désinstaller Passload
Exec=/usr/bin/python3 -IB {desktop_arg(APP / "install.py")} --remove
""".encode())
    # systemd expands % specifiers and shell-style variables unless disabled.
    updater = str(APP / "install.py").replace('%', '%%').replace('"', '\\"')
    write(SERVICE, f"""[Unit]
Description=Mise à jour de Passload

[Service]
Type=oneshot
ExecStart=:/usr/bin/python3 -IB "{updater}" --update
TimeoutStartSec=12min
""".encode())
    write(TIMER, f"""[Unit]
Description=Vérification horaire des mises à jour de Passload

[Timer]
OnCalendar=hourly
Persistent=true
AccuracySec=1min
Unit={SERVICE.name}

[Install]
WantedBy=timers.target
""".encode())
    try:
        systemctl("daemon-reload")
        systemctl("enable", "--now", TIMER.name)
        systemctl("is-active", "--quiet", TIMER.name)
        WATCH.unlink(missing_ok=True)
    except (OSError, RuntimeError, subprocess.TimeoutExpired):
        # Desktops without a systemd user manager use XDG autostart.
        write(WATCH, f"""[Desktop Entry]
Type=Application
Name=Passload Updates
Exec=/usr/bin/python3 -IB {desktop_arg(APP / "install.py")} --watch
Terminal=false
""".encode())
        subprocess.Popen(["/usr/bin/python3", "-IB", APP / "install.py", "--watch"],
                         cwd=Path.home(), start_new_session=True, stdin=subprocess.DEVNULL,
                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def install(package, expected=None):
    if not DATA.is_absolute() or not CONFIG.is_absolute() or any(c in str(DATA) for c in "\r\n\\"):
        raise ValueError("Chemin de données XDG incompatible.")
    APP.mkdir(parents=True, exist_ok=True)
    binary = package.read("passload")
    if hashlib.sha256(binary).hexdigest() != package.read("sha256").decode():
        raise ValueError("Installateur endommagé.")
    with tempfile.TemporaryDirectory(dir=APP) as stage:
        candidate = Path(stage) / "passload"
        write(candidate, binary, 0o755)
        bundled = version(candidate)
        if expected and bundled != expected:
            raise ValueError("Le moteur ne correspond pas à la version annoncée.")
        try:
            current = version(ENGINE)
        except (OSError, ValueError, subprocess.SubprocessError):
            current = ()
        if current < bundled or (current == bundled and expected is None):
            candidate.replace(ENGINE)
    if bundled >= desktop_version():
        for name in package.namelist():
            if name in ("gui.py", "icon.png", "LICENSE", "NOTICE") or (
                    name.startswith("third-party/") and len(Path(name).parts) == 2 and name.endswith(".txt")):
                write(APP / name, package.read(name))
        write(APP / "install.py", package.read("__main__.py"))
        write(UI_VERSION, ".".join(map(str, bundled)).encode())
    if expected is not None:
        return
    if not os.path.lexists(LINK):
        LINK.parent.mkdir(parents=True, exist_ok=True)
        try:
            LINK.symlink_to(ENGINE)
        except OSError:
            pass  # Some filesystems (including exFAT) cannot create this optional link.
    register()


def remove():
    managed = not WATCH.exists()
    WATCH.unlink(missing_ok=True)
    if managed:
        systemctl("disable", "--now", TIMER.name)
        systemctl("stop", SERVICE.name)
    if STARTUP.exists() and str(ENGINE) in STARTUP.read_text():
        STARTUP.unlink()
    for path in (TIMER, SERVICE, DESKTOP):
        path.unlink(missing_ok=True)
    if managed:
        systemctl("daemon-reload")
    if LINK.is_symlink() and LINK.readlink() == ENGINE:
        LINK.unlink()
    for name in ("passload", ".passload.update.lock", "install.py", "gui.py", "icon.png", "desktop-version",
                 "LICENSE", "NOTICE", "third-party/DotNet-MIT.txt", "third-party/DotNet-Notices.txt",
                 "third-party/Mono.Nat-MIT.txt", "third-party/QRCoder-MIT.txt",
                 "third-party/ASP.NET-Notices.txt", "third-party/Barlow-OFL.txt", "third-party/Linux-MIT.txt", ".watch.lock", ".update.lock"):
        (APP / name).unlink(missing_ok=True)
    for folder in (APP / "third-party", APP):
        if folder.is_dir() and not any(folder.iterdir()):
            folder.rmdir()


def watch():
    with (APP / ".watch.lock").open("a") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return
        while WATCH.exists():
            for _ in range(60):
                time.sleep(60)
                if not WATCH.exists():
                    return
            subprocess.run(["/usr/bin/python3", "-IB", APP / "install.py", "--update"])


def message(text, question=False):
    if shutil.which("kdialog"):
        return subprocess.call(["kdialog", "--title", "Passload", "--yesno" if question else "--sorry", text]) == 0
    if shutil.which("zenity"):
        return subprocess.call(["zenity", "--question" if question else "--info", "--title=Passload", "--text", text]) == 0
    try:
        from tkinter import messagebox
        return (messagebox.askyesno if question else messagebox.showinfo)("Passload", text)
    except Exception:
        print(text, file=sys.stderr)
        return False


def main():
    if os.getuid() == 0:
        message("Ouvre cet installateur dans ta session sans sudo.")
        return 1
    if sys.argv[1:] == ["--watch"]:
        watch()
        return 0
    if sys.argv[1:] == ["--update"]:
        with (APP / ".update.lock").open("a") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            update()
        return 0
    uninstall = sys.argv[1:] == ["--remove"]
    try:
        if uninstall:
            if message("Désinstaller Passload et ses mises à jour automatiques ?", question=True):
                remove()
            return 0
        with zipfile.ZipFile(sys.argv[0]) as package:
            install(package)
    except Exception as exc:
        message(f"Opération incomplète.\n{exc}")
        return 1
    os.chdir(Path.home())
    os.execv(ENGINE, [str(ENGINE), "--desktop"])


if __name__ == "__main__":
    sys.exit(main())

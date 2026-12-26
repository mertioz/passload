"""Exercise a built installer under a temporary XDG tree, without changing the user session."""
import os
import hashlib
import io
import json
from pathlib import Path
import runpy
import subprocess
import sys
import tempfile
from unittest.mock import Mock, call, patch
import zipfile


def check(installer, root):
    root = root.resolve()
    os.environ.update(HOME=str(root), XDG_DATA_HOME=str(root / "Données locales"),
                      XDG_CONFIG_HOME=str(root / "config"), XDG_CACHE_HOME=str(root / "cache"),
                      XDG_STATE_HOME=str(root / "state"), TMPDIR=str(root),
                      XDG_RUNTIME_DIR=str(root),
                      DOTNET_BUNDLE_EXTRACT_BASE_DIR=str(root / "dotnet"),
                      DOTNET_EnableDiagnostics="0", QT_QPA_PLATFORM="offscreen",
                      DBUS_SESSION_BUS_ADDRESS="unix:path=" + str(root / "no-dbus"))
    import install
    assert install.APP.is_relative_to(root)
    install.systemctl = Mock()
    with zipfile.ZipFile(installer) as package:
        assert package.testzip() is None
        assert package.read("__main__.py") == Path(install.__file__).read_bytes()
        install.install(package)
        original = install.version(install.ENGINE)
        assert original
        install.systemctl.assert_has_calls([
            call("daemon-reload"), call("enable", "--now", install.TIMER.name),
            call("is-active", "--quiet", install.TIMER.name)])
        subprocess.run(["desktop-file-validate", install.DESKTOP], check=True)
        assert str(install.APP / "gui.py") in install.DESKTOP.read_text()
        assert " --update" in install.SERVICE.read_text()
        assert "OnCalendar=hourly" in install.TIMER.read_text()
        assert "Persistent=true" in install.TIMER.read_text()
        assert install.ICON.exists()
        if "--units" in sys.argv:
            subprocess.run(["systemd-analyze", "--user", "verify", "--man=no", "--generators=no",
                            install.SERVICE, install.TIMER], check=True)
        # Reopening an older installer must keep a more recent engine.
        install.ENGINE.write_text("#!/bin/sh\necho 999.0.0\n")
        install.install(package)
        assert install.version(install.ENGINE) == (999, 0, 0)
        install.ENGINE.unlink()
        install.install(package)
        assert install.version(install.ENGINE) == original

    payload = installer.read_bytes()
    asset = dict(name=install.ASSET, size=len(payload), digest="sha256:" + "0" * 64)
    release = dict(tag_name="v" + ".".join(map(str, original)), assets=[asset])
    install.UI_VERSION.write_text("0.0.1")
    (install.APP / "gui.py").write_text("# previous version")
    for valid in (False, True):
        if valid:
            asset["digest"] = "sha256:" + hashlib.sha256(payload).hexdigest()
        with patch.object(install, "fetch", side_effect=[io.BytesIO(json.dumps(release).encode()),
                                                        io.BytesIO(payload)]):
            try:
                install.update()
                assert valid
            except ValueError as exc:
                assert not valid and "SHA-256" in str(exc)
                assert install.desktop_version() == (0, 0, 1)
                assert (install.APP / "gui.py").read_text() == "# previous version"
    assert install.desktop_version() == original
    assert (install.APP / "gui.py").read_bytes() == Path(install.__file__).with_name("gui.py").read_bytes()

    if "--gui" in sys.argv:
        from PySide6.QtWidgets import QApplication
        app = QApplication([])
        gui = runpy.run_path(str(install.APP / "gui.py"))
        with patch.object(gui["QProcess"], "start") as start:
            window = gui["Passload"]()
            window.show()
            app.processEvents()
            start.assert_called_once_with("systemctl", ["--user", "start", install.SERVICE.name])
            window.checked(1)
            assert window.check.isEnabled() and "locale" in window.status.text()
            window.select([install.ICON])
            window.action.click()
            start.assert_called_with(str(install.ENGINE), ["--local", "--duration", "1h",
                                                           "--", str(install.ICON)])
            window.pages.setCurrentIndex(0)
            window.receive.click()
            assert window.source.isVisible() and not window.action.isEnabled()
            window.close()
    install.remove()
    install.systemctl.assert_has_calls([call("disable", "--now", install.TIMER.name),
                                      call("stop", install.SERVICE.name), call("daemon-reload")])
    for path in (install.DESKTOP, install.TIMER, install.SERVICE, install.APP, install.LINK):
        assert not os.path.lexists(path), path
    print("Installation, réinstallation, protection de version et suppression validées.")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(dir=Path(sys.argv[1]).resolve().parent) as work:
        check(Path(sys.argv[1]), Path(work))

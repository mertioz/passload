"""Small KDE front end for the official portable Passload engine."""
import os
from pathlib import Path
import subprocess
import sys

from PySide6.QtCore import QProcess, QStandardPaths, Qt, QTimer
from PySide6.QtGui import QColor, QIcon, QPainter, QPen
from PySide6.QtWidgets import (
    QApplication, QComboBox, QFileDialog, QHBoxLayout, QLabel, QLineEdit,
    QMessageBox, QPushButton, QStackedWidget, QVBoxLayout, QWidget,
)

APP = Path(__file__).resolve().parent
ENGINE = str(APP / "passload")
SERVICE = "passload-cachyos-update.service"
GUI_FILE = Path(__file__).resolve()
GUI_STAMP = GUI_FILE.stat().st_ino
STYLE = """
QWidget { background: #f5f6f8; color: #202427; font-size: 14px; }
QLabel#brand { font-size: 25px; font-weight: 750; letter-spacing: -1px; }
QLabel#note { font-size: 13px; color: #52616a; }
QLabel#heading { font-size: 19px; font-weight: 650; }
QPushButton, QLineEdit, QComboBox {
    border: 1px solid #cdd4d9; border-radius: 9px; padding: 10px 14px;
    background: white; selection-background-color: #166c56; selection-color: white;
}
QPushButton { font-weight: 600; }
QPushButton:hover, QLineEdit:focus, QComboBox:hover { border-color: #16735a; }
QPushButton:checked, QPushButton#primary { background: #202427; color: white; border-color: #202427; }
QPushButton#primary:hover { background: #126249; border-color: #126249; }
QPushButton#primary:disabled { background: #e2e6e9; color: #63707a; border-color: #e2e6e9; }
QPushButton#files { border: 2px dashed #96bfb2; background: #eaf5f0; color: #104c3c; }
QPushButton#files:hover { background: #dbefe6; }
QPushButton#stop { color: #ad2828; border-color: #e4baba; }
QPushButton#check { padding: 5px 9px; font-size: 12px; }
QComboBox::drop-down { border: none; width: 26px; }
QComboBox QAbstractItemView { background: white; selection-background-color: #126249; selection-color: white; }
"""


def label(text, style="note"):
    item = QLabel(text)
    item.setTextFormat(Qt.PlainText)
    item.setObjectName(style)
    item.setWordWrap(True)
    return item


def button(text, callback, style=""):
    item = QPushButton(text)
    item.setObjectName(style)
    item.setCursor(Qt.PointingHandCursor)
    item.clicked.connect(callback)
    return item


def row(*items):
    layout = QHBoxLayout()
    for item in items:
        layout.addWidget(item)
    return layout


class Options(QComboBox):
    def paintEvent(self, event):
        super().paintEvent(event)
        painter = QPainter(self)
        painter.setRenderHint(QPainter.Antialiasing)
        painter.setPen(QPen(QColor("#52616a"), 2, Qt.SolidLine, Qt.RoundCap))
        x, y = self.width() - 21, self.height() // 2
        painter.drawLine(x - 4, y - 2, x, y + 2)
        painter.drawLine(x, y + 2, x + 4, y - 2)


class Passload(QWidget):
    def __init__(self, files=()):
        super().__init__()
        self.setWindowTitle("Passload")
        self.setWindowIcon(QIcon(str(APP / "icon.png")))
        self.setStyleSheet(STYLE)
        self.setAcceptDrops(True)
        self.setMinimumWidth(505)
        self.resize(540, 450)
        self.files = []
        self.closing = self.stopping = False
        self.job = QProcess(self)
        self.job.readyReadStandardOutput.connect(self.read_link)
        self.job.finished.connect(self.finished)
        self.job.errorOccurred.connect(self.process_error)
        self.update = QProcess(self)
        self.update.finished.connect(self.checked)
        self.update.errorOccurred.connect(self.update_error)

        layout = QVBoxLayout(self)
        layout.setContentsMargins(26, 23, 26, 20)
        layout.setSpacing(16)
        icon = QLabel()
        icon.setPixmap(self.windowIcon().pixmap(38, 38))
        brand = row(icon, label("Passload", "brand"))
        brand.setSpacing(10)
        brand.addStretch()
        self.version = label("")
        brand.addWidget(self.version)
        layout.addLayout(brand)

        self.pages = QStackedWidget()
        layout.addWidget(self.pages, 1)
        self.form = QWidget()
        self.pages.addWidget(self.form)
        form = QVBoxLayout(self.form)
        form.setContentsMargins(0, 0, 0, 0)
        form.setSpacing(16)
        self.send = button("Envoyer", lambda: self.switch(True))
        self.receive = button("Recevoir", lambda: self.switch(False))
        for tab in (self.send, self.receive):
            tab.setCheckable(True)
        form.addLayout(row(self.send, self.receive))
        self.choose = button("", self.browse, "files")
        self.choose.setMinimumHeight(100)
        form.addWidget(self.choose, 1)
        self.network = Options()
        self.network.addItems(["Réseau local", "Internet"])
        self.duration = Options()
        for text, value in (("15 minutes", "15m"), ("1 heure", "1h"), ("6 heures", "6h"),
                            ("24 heures", "1d"), ("7 jours", "7d")):
            self.duration.addItem(text, value)
        self.duration.setCurrentIndex(1)
        form.addLayout(row(self.network, self.duration))
        self.hint = label("Télécharger un partage", "heading")
        self.help = label("Colle le lien Passload complet. Pour recevoir plusieurs fichiers, choisis un nom en .zip.")
        self.paste = button("Coller", lambda: self.source.setText(QApplication.clipboard().text().strip()))
        self.source = QLineEdit()
        self.source.setPlaceholderText("https://…")
        self.source.textChanged.connect(self.refresh)
        form.addWidget(self.hint)
        form.addWidget(self.help, 1)
        form.addLayout(row(self.source, self.paste))
        self.action = button("", self.start, "primary")
        form.addWidget(self.action)

        active = QWidget()
        self.pages.addWidget(active)
        panel = QVBoxLayout(active)
        panel.setContentsMargins(0, 0, 0, 0)
        panel.setSpacing(14)
        panel.addStretch()
        self.title = label("", "heading")
        self.info = label("")
        self.link = QLineEdit()
        self.link.setReadOnly(True)
        self.copy = button("Copier", self.copy_link, "primary")
        self.stop = button("Arrêter", self.cancel, "stop")
        panel.addWidget(self.title)
        panel.addWidget(self.info)
        panel.addLayout(row(self.link, self.copy))
        panel.addStretch()
        panel.addWidget(self.stop)

        self.status = label("")
        self.check = button("Vérifier", self.check_update, "check")
        footer = row(self.status, self.check)
        footer.setStretch(0, 1)
        layout.addLayout(footer)
        self.select(files)
        self.check_update()

    def check_update(self):
        self.check.setEnabled(False)
        self.status.setText("Recherche de mises à jour…")
        # A concurrent timer and launch share the same oneshot service.
        # Closing the window does not cancel a running download.
        self.update.start("systemctl", ["--user", "start", SERVICE])

    def update_error(self, error):
        if error == QProcess.FailedToStart:
            self.checked(1)

    def checked(self, code, *_):
        self.check.setEnabled(True)
        if not code and GUI_FILE.exists() and GUI_FILE.stat().st_ino != GUI_STAMP:
            if self.job.state() == QProcess.NotRunning and self.send.isChecked() and not self.source.text():
                os.execv("/usr/bin/python3", ["python3", "-IB", str(GUI_FILE), *self.files])
            self.status.setText("Mise à jour installée. Nouvelle interface à la prochaine ouverture.")
            return
        try:
            version = subprocess.check_output([ENGINE, "--version"], text=True, timeout=5).strip()
            self.version.setText("v" + version)
        except (OSError, subprocess.SubprocessError):
            self.status.setText("Moteur indisponible. Relance l’installateur.")
            return
        self.status.setText("Vérification impossible. Version locale disponible." if code else
                            "Passload est à jour.")
        self.status.setToolTip(bytes(self.update.readAllStandardError()).decode(errors="replace"))

    def switch(self, sending):
        self.send.setChecked(sending)
        self.receive.setChecked(not sending)
        for widget in (self.network, self.duration, self.choose):
            widget.setVisible(sending)
        for widget in (self.hint, self.help, self.source, self.paste):
            widget.setVisible(not sending)
        self.action.setText("Créer le lien" if sending else "Enregistrer sous…")
        self.refresh()

    def refresh(self):
        self.action.setEnabled(bool(self.files if self.send.isChecked() else self.source.text().strip()))

    def select(self, files):
        self.files = [str(Path(f).absolute()) for f in files if Path(f).is_file()]
        if self.files:
            name = Path(self.files[0]).name
            summary = name if len(self.files) == 1 else f"{len(self.files)} fichiers sélectionnés"
            text = self.choose.fontMetrics().elidedText(summary, Qt.ElideMiddle, 390) + "\nModifier la sélection"
        else:
            text = "Choisir des fichiers\nou les déposer ici"
        self.choose.setText(text.replace("&", "&&"))
        self.choose.setToolTip("\n".join(self.files))
        self.switch(True)

    def browse(self):
        files, _ = QFileDialog.getOpenFileNames(self, "Fichiers à partager")
        if files:
            self.select(files)

    def dragEnterEvent(self, event):
        urls = event.mimeData().urls()
        if self.pages.currentIndex() == 0 and urls and all(Path(u.toLocalFile()).is_file() for u in urls):
            event.acceptProposedAction()

    def dropEvent(self, event):
        self.select([u.toLocalFile() for u in event.mimeData().urls()])
        event.acceptProposedAction()

    def start(self):
        self.sending = self.send.isChecked()
        if self.sending:
            scope = ["--local"] if self.network.currentIndex() == 0 else []
            args = [*scope, "--duration", self.duration.currentData(), "--", *self.files]
            self.title.setText("Création du lien…")
            self.info.setText("Garde cette fenêtre ouverte pendant le partage.")
        else:
            folder = QStandardPaths.writableLocation(QStandardPaths.DownloadLocation)
            target, _ = QFileDialog.getSaveFileName(self, "Enregistrer sous", folder + "/",
                                                    options=QFileDialog.DontConfirmOverwrite)
            if not target:
                return
            if Path(target).exists():
                QMessageBox.warning(self, "Passload", "Ce fichier existe déjà. Choisis un autre nom.")
                return
            args = ["--receive", self.source.text().strip(), target]
            self.title.setText("Réception en cours…")
            self.info.setText(Path(target).name)
        self.link.clear()
        self.link.hide()
        self.copy.hide()
        self.stop.setText("Annuler")
        self.stop.setEnabled(True)
        self.stopping = False
        self.pages.setCurrentIndex(1)
        self.job.start(ENGINE, args)

    def read_link(self):
        while self.job.canReadLine():
            url = bytes(self.job.readLine()).decode(errors="replace").strip()
            if self.sending and not self.stopping and url.startswith("https://"):
                self.title.setText("Lien disponible")
                self.link.setText(url)
                self.link.setCursorPosition(0)
                self.link.show()
                self.copy.setText("Copier")
                self.copy.show()
                self.stop.setText("Arrêter le partage")

    def copy_link(self):
        QApplication.clipboard().setText(self.link.text())
        self.copy.setText("Copié")

    def cancel(self):
        self.stopping = True
        self.stop.setEnabled(False)
        self.title.setText("Arrêt en cours…")
        self.job.terminate()

    def process_error(self, error):
        if error == QProcess.FailedToStart:
            self.finished(1)

    def finished(self, code, *_):
        self.pages.setCurrentIndex(0)
        self.link.clear()
        error = bytes(self.job.readAllStandardError()).decode(errors="replace").strip()
        if self.closing:
            QTimer.singleShot(0, self.close)
        elif not self.stopping:
            if code:
                message = QMessageBox(QMessageBox.Warning, "Passload", "", parent=self)
                message.setTextFormat(Qt.PlainText)
                message.setText(error or "Impossible de lancer Passload.")
                message.exec()
            elif not self.sending:
                QMessageBox.information(self, "Passload", "Téléchargement terminé.")
            else:
                QMessageBox.information(self, "Passload", "Le partage est terminé.")

    def closeEvent(self, event):
        if self.job.state() != QProcess.NotRunning:
            event.ignore()
            if not self.closing and (self.stopping or QMessageBox.question(
                    self, "Passload", "Arrêter le transfert et fermer Passload ?",
                    defaultButton=QMessageBox.No) == QMessageBox.Yes):
                self.closing = True
                self.cancel()
                if self.job.state() == QProcess.NotRunning:
                    QTimer.singleShot(0, self.close)
            return
        if self.update.state() != QProcess.NotRunning:
            self.update.terminate()
            self.update.waitForFinished(500)
        event.accept()


if __name__ == "__main__":
    app = QApplication(sys.argv[:1])
    app.setApplicationName("Passload")
    app.setDesktopFileName("site.aymen.Passload.CachyOS")
    window = Passload(sys.argv[1:])
    window.show()
    sys.exit(app.exec())

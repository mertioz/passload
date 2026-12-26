"""Isolated WebRTC renderer. Accept commands only over the parent process pipes."""
import json
import re
import sys
import threading
from PySide6.QtCore import QObject, QUrl, Signal
from PySide6.QtWidgets import QApplication
from PySide6.QtWebEngineCore import QWebEnginePage, QWebEngineScript

origin = sys.argv[1]
if not re.fullmatch(r"http://127\.0\.0\.1:[0-9]+/engine/host", origin):
    sys.exit(1)


class Host(QWebEnginePage):
    command = Signal(str)

    def acceptNavigationRequest(self, url, kind, main):
        return main and url.toString() == origin

    def javaScriptConsoleMessage(self, level, message, line, source):
        if self.url().toString() == origin and message.startswith("passload:"):
            print(message[9:], flush=True)

    def dispatch(self, line):
        if not line:
            app.quit()
        elif self.url().toString() == origin:
            self.runJavaScript("window.deliver({data:" + json.dumps(json.loads(line)) + "})")


def receive():
    for line in sys.stdin:
        page.command.emit(line)
    page.command.emit("")


app = QApplication(sys.argv[:1])
page = Host()
page.command.connect(page.dispatch)
page.renderProcessTerminated.connect(lambda *_: app.quit())
page.loadFinished.connect(lambda ok: None if ok else app.quit())
bridge = QWebEngineScript()
bridge.setInjectionPoint(QWebEngineScript.DocumentCreation)
bridge.setWorldId(QWebEngineScript.MainWorld)
bridge.setSourceCode("""
window.chrome = window.chrome || {};
window.chrome.webview = {
  postMessage: value => console.info("passload:" + JSON.stringify(value)),
  addEventListener: (type, fun) => { if (type === "message") window.deliver = fun; }
};
""")
page.scripts().insert(bridge)
page.load(QUrl(origin))
threading.Thread(target=receive, daemon=True).start()
app.exec()

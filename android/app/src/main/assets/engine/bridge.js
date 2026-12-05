const events = new EventTarget();
window.chrome ??= {};
window.chrome.webview = {
  addEventListener: (type, handler) => events.addEventListener(type, handler),
  postMessage: value => PassloadNative.postMessage(JSON.stringify(value)),
};
window.passloadHostReceive = data => events.dispatchEvent(new MessageEvent("message", {data}));

const events = new EventTarget();
const publish = message => window.webkit.messageHandlers.passload.postMessage(message);
const encode = data => btoa(String.fromCharCode(...new Uint8Array(data)))
  .replace(/=/g, "").replace(/\+/g, "-").replace(/\//g, "_");
const send = data => events.dispatchEvent(new MessageEvent("message", {data}));

window.chrome ??= {};
window.chrome.webview = {
  addEventListener: (type, handler) => events.addEventListener(type, handler),
  postMessage: publish,
};

window.passloadPrepare = async (token, until) => {
  try {
    const pair = await crypto.subtle.generateKey({name:"ECDH", namedCurve:"P-256"}, true, ["deriveBits"]);
    const room = encode(await crypto.subtle.exportKey("raw", pair.publicKey));
    const owner = encode(await crypto.subtle.exportKey("pkcs8", pair.privateKey));
    const key = encode(crypto.getRandomValues(new Uint8Array(32)));
    publish({op:"invite", token, room, key, until});
    send({op:"start", token, room, key, owner, until});
  } catch {
    publish({op:"failed", token});
  }
};

window.passloadStop = token => send({op:"stop", token});

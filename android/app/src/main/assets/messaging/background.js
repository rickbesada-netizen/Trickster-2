// Receives the logins (cookies) saved by the Windows app from Trickster's phone app and puts them
// into this profile's browser, then reports back how many were accepted.
const port = browser.runtime.connectNative("trickster");
port.onMessage.addListener(async (msg) => {
  if (!msg || msg.type !== "cookies") return;
  let ok = 0;
  for (const c of msg.cookies) {
    try {
      const d = { url: c.url, name: c.name, value: c.value, path: c.path, secure: !!c.secure, httpOnly: !!c.httpOnly };
      if (c.domain) d.domain = c.domain;
      if (c.sameSite) d.sameSite = c.sameSite;
      if (c.expirationDate) d.expirationDate = c.expirationDate;
      if (await browser.cookies.set(d)) ok++;
    } catch (e) { /* skip a cookie the browser refuses */ }
  }
  port.postMessage({ type: "done", ok: ok, total: msg.cookies.length });
});
port.postMessage({ type: "ready" });

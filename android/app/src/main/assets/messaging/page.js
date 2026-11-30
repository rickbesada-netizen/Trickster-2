// Runs in every web page: tells the Trickster app when a login field is focused, hands over a
// password the user just typed (so the app can offer to save it), and fills in a saved login.
(function () {
  var port = browser.runtime.connectNative("trickster-page");
  var lastUser = "";

  function setVal(el, v) {
    var setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value").set;
    setter.call(el, v);
    el.dispatchEvent(new Event("input", { bubbles: true }));
    el.dispatchEvent(new Event("change", { bubbles: true }));
  }
  function visible(e) {
    var r = e.getBoundingClientRect();
    return r.width > 0 && r.height > 0 && !e.disabled;
  }
  function fields() {
    var pw = [].slice.call(document.querySelectorAll("input[type=password]")).filter(visible)[0];
    var users = [].slice.call(document.querySelectorAll("input[type=email],input[type=text],input[type=tel],input:not([type])"))
      .filter(function (e) { return visible(e) && !e.readOnly; });
    return { pw: pw, user: users[0] };
  }

  port.onMessage.addListener(function (m) {
    if (!m || m.type !== "fill") return;
    var f = fields();
    if (f.user && !f.user.value && m.user) setVal(f.user, m.user);
    if (f.pw && m.pass) setVal(f.pw, m.pass);
  });

  // sites like Google ask for the email on one page and the password on the next: remember the email
  function remember() {
    var f = fields();
    if (f.user && f.user.value) {
      lastUser = f.user.value;
      try { sessionStorage.setItem("__tr_u", lastUser); } catch (e) {}
    }
  }
  function capture() {
    var f = fields();
    if (!f.pw || !f.pw.value) return;
    var u = (f.user && f.user.value) || lastUser || "";
    if (!u) { try { u = sessionStorage.getItem("__tr_u") || ""; } catch (e) {} }
    port.postMessage({ type: "capture", origin: location.origin, user: u, pass: f.pw.value });
  }

  document.addEventListener("input", function (e) { if (e.target && e.target.type !== "password") remember(); }, true);
  document.addEventListener("submit", capture, true);
  document.addEventListener("click", function (e) {
    var b = e.target && e.target.closest && e.target.closest("button,input[type=submit],[role=button]");
    if (b) capture();
  }, true);
  document.addEventListener("keydown", function (e) { if (e.key === "Enter") capture(); }, true);
  // also when the user leaves the password box or changes it
  document.addEventListener("focusout", function (e) { if (e.target && e.target.type === "password") capture(); }, true);
  document.addEventListener("change", function (e) { if (e.target && e.target.type === "password") capture(); }, true);
  window.addEventListener("pagehide", capture, true);
  document.addEventListener("focusin", function (e) {
    var t = e.target;
    if (t && t.tagName === "INPUT" && ["email", "text", "password", "tel", ""].indexOf(t.type || "") >= 0)
      port.postMessage({ type: "focus", origin: location.origin });
  }, true);

  port.postMessage({ type: "hello", origin: location.origin });
})();

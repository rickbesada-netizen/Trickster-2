(function () {
  "use strict";
  var C = window.CLIENT_PAGE;
  var token = new URLSearchParams(location.search).get("t") || "";
  var pollTimer = null;
  var $ = function (id) { return document.getElementById(id); };
  var platformName = { tiktok: "TikTok", instagram: "Instagram", facebook: "Facebook", youtube: "YouTube" };

  function rpc(fn, body) {
    return fetch(C.supabaseUrl + "/rest/v1/rpc/" + fn, {
      method: "POST",
      headers: { apikey: C.supabaseKey, Authorization: "Bearer " + C.supabaseKey, "Content-Type": "application/json" },
      body: JSON.stringify(body)
    }).then(function (r) {
      if (!r.ok) { throw new Error("Request failed (" + r.status + ")"); }
      return r.json();
    });
  }

  function show(id) {
    ["loading", "invalid", "consent", "active", "revoked", "done"].forEach(function (s) { $(s).hidden = (s !== id); });
  }

  function fillText(cls, value) {
    Array.prototype.forEach.call(document.getElementsByClassName(cls), function (el) { el.textContent = value; });
  }

  // ---- active page: code requests, updated in place so typing is never interrupted ----
  function renderRequests(list) {
    var box = $("requests");
    var wanted = {};
    list.forEach(function (r) { wanted[r.id] = r; });
    Array.prototype.slice.call(box.children).forEach(function (el) {
      if (!wanted[el.dataset.id]) { box.removeChild(el); }
    });
    list.forEach(function (r) {
      if (box.querySelector('[data-id="' + r.id + '"]')) { return; }
      var card = document.createElement("div");
      card.className = "req";
      card.dataset.id = r.id;
      var title = document.createElement("strong");
      title.textContent = (platformName[r.platform] || "The app") + " just sent you a code";
      var hint = document.createElement("span");
      hint.textContent = "Type the numbers from the text message here:";
      var input = document.createElement("input");
      input.setAttribute("inputmode", "numeric");
      input.setAttribute("autocomplete", "one-time-code");
      input.setAttribute("aria-label", "Verification code");
      input.maxLength = 12;
      var msg = document.createElement("p");
      msg.className = "error";
      msg.setAttribute("role", "alert");
      var send = document.createElement("button");
      send.className = "primary";
      send.textContent = "Send code";
      send.addEventListener("click", function () {
        msg.textContent = "";
        if (input.value.replace(/\s/g, "").length < 3) { msg.textContent = "Type the code from the text message."; return; }
        send.disabled = true;
        rpc("client_submit_code", { p_token: token, p_request: r.id, p_code: input.value }).then(function (res) {
          if (res.ok) {
            card.textContent = "";
            var thanks = document.createElement("strong");
            thanks.textContent = "Thanks, that's been sent. You don't need to do anything else.";
            card.appendChild(thanks);
          } else {
            msg.textContent = res.message || "That didn't work. Please try again.";
            send.disabled = false;
          }
        }).catch(function () { msg.textContent = "No connection. Please try again."; send.disabled = false; });
      });
      card.appendChild(title); card.appendChild(hint); card.appendChild(input); card.appendChild(msg); card.appendChild(send);
      box.appendChild(card);
    });
  }

  // ---- apps the client allows ----
  var appsBuilt = false, appsSaving = false;
  function renderApps(known, allowed) {
    var box = $("apps-list");
    if (!appsBuilt) {
      box.textContent = "";
      (known || []).forEach(function (k) {
        var label = document.createElement("label");
        label.className = "agree";
        var cb = document.createElement("input");
        cb.type = "checkbox"; cb.value = k;
        cb.addEventListener("change", saveApps);
        label.appendChild(cb);
        label.appendChild(document.createTextNode(" " + (platformName[k] || k)));
        box.appendChild(label);
      });
      appsBuilt = true;
    }
    if (!appsSaving) {
      Array.prototype.forEach.call(box.querySelectorAll("input"), function (cb) { cb.checked = (allowed || []).indexOf(cb.value) !== -1; });
    }
    $("iphone-apps").textContent = (allowed || []).map(function (k) { return platformName[k] || k; }).join(", ") || "none selected";
  }
  function saveApps() {
    var picked = Array.prototype.map.call($("apps-list").querySelectorAll("input:checked"), function (cb) { return cb.value; });
    appsSaving = true; $("apps-msg").textContent = "Saving...";
    rpc("client_set_apps", { p_token: token, p_apps: picked }).then(function (res) {
      appsSaving = false;
      $("apps-msg").textContent = res && res.ok ? "Saved." : ((res && res.message) || "Could not save. Please try again.");
      $("iphone-apps").textContent = picked.map(function (k) { return platformName[k] || k; }).join(", ") || "none selected";
    }).catch(function () { appsSaving = false; $("apps-msg").textContent = "No connection. Please try again."; });
  }

  // ---- activity log ----
  function activityText(a) {
    var app = platformName[a.platform] || "An app";
    var biz = C.businessName.charAt(0).toUpperCase() + C.businessName.slice(1);
    switch (a.action) {
      case "requested": return biz + " asked for a " + app + " code.";
      case "received": return "A " + app + " code arrived.";
      case "used": return "The " + app + " code was used to sign in.";
      case "expired": return "A " + app + " code request ran out of time and was erased.";
      case "cancelled": return "A " + app + " code request was cancelled.";
      case "consented": return "You agreed to the terms.";
      case "apps_changed": return "You changed which apps are allowed.";
      case "access_ended": return "Your access period ended. Your number was erased.";
      case "revoked": return "You switched off access. Your number was erased.";
      default: return null;
    }
  }
  function renderActivity(list) {
    var ul = $("activity-list");
    ul.textContent = "";
    var shown = 0;
    (list || []).forEach(function (a) {
      var text = activityText(a);
      if (!text) { return; }
      var li = document.createElement("li");
      var when = document.createElement("span");
      when.className = "when";
      var d = new Date(a.at);
      when.textContent = isNaN(d.getTime()) ? "" : d.toLocaleString([], { day: "numeric", month: "short", hour: "numeric", minute: "2-digit" });
      li.appendChild(when);
      li.appendChild(document.createTextNode(" " + text));
      ul.appendChild(li); shown++;
    });
    if (!shown) { var li2 = document.createElement("li"); li2.textContent = "Nothing yet."; ul.appendChild(li2); }
  }

  function load(first) {
    return rpc("client_info", { p_token: token }).then(function (info) {
      if (!info.found) { stopPoll(); show("invalid"); return; }
      var cap = C.businessName.charAt(0).toUpperCase() + C.businessName.slice(1);
      fillText("biz", C.businessName);
      fillText("biz-cap", cap);
      fillText("contact", C.contact);
      $("who").textContent = cap;
      if (info.status === "invited") {
        $("c-name").textContent = info.name;
        if (first) { $("f-name").value = ""; }
        show("consent");
      } else if (info.status === "active") {
        $("a-name").textContent = info.name;
        renderRequests(info.requests || []);
        // Older database setup (before the new setup code is run): hide the two new sections.
        var note = $("access-note");
        if (info.access_until) {
          var d = new Date(info.access_until);
          note.textContent = "Your access is set to end on " + d.toLocaleDateString([], { day: "numeric", month: "long", year: "numeric" }) + ". You can switch it off earlier at any time.";
          note.hidden = false;
        } else { note.hidden = true; }
        $("apps").hidden = !info.known_apps;
        $("activity").hidden = !info.known_apps;
        if (info.known_apps) { renderApps(info.known_apps, info.allowed_apps); renderActivity(info.activity); }
        show("active");
        startPoll();
      } else {
        stopPoll(); show("revoked");
      }
    });
  }

  function startPoll() {
    if (pollTimer) { return; }
    pollTimer = setInterval(function () { load(false).catch(function () {}); }, 4000);
  }
  function stopPoll() { if (pollTimer) { clearInterval(pollTimer); pollTimer = null; } }

  // ---- consent form ----
  $("consent-form").addEventListener("submit", function (e) {
    e.preventDefault();
    var err = $("consent-error");
    err.textContent = "";
    var os = document.querySelector('input[name="os"]:checked');
    if ($("f-name").value.trim().length < 2) { err.textContent = "Please type your full name."; return; }
    if ($("f-phone").value.replace(/[^0-9+]/g, "").length < 8) { err.textContent = "Please enter your mobile number."; return; }
    if (!os) { err.textContent = "Please choose the kind of phone."; return; }
    if (!$("f-agree").checked) { err.textContent = "Please tick the box to agree."; return; }
    $("consent-submit").disabled = true;
    rpc("client_consent", {
      p_token: token, p_name: $("f-name").value, p_phone: $("f-phone").value, p_os: os.value, p_version: C.consentVersion
    }).then(function (res) {
      if (res.ok) { show("done"); }
      else { err.textContent = res.message || "That didn't work. Please try again."; $("consent-submit").disabled = false; }
    }).catch(function () { err.textContent = "No connection. Please try again."; $("consent-submit").disabled = false; });
  });
  $("done-continue").addEventListener("click", function () { load(false).catch(function () { show("invalid"); }); });

  // ---- switching off ----
  $("revoke-btn").addEventListener("click", function () { $("revoke-btn").hidden = true; $("revoke-confirm").hidden = false; });
  $("revoke-no").addEventListener("click", function () { $("revoke-btn").hidden = false; $("revoke-confirm").hidden = true; });
  $("revoke-yes").addEventListener("click", function () {
    $("revoke-yes").disabled = true;
    rpc("client_revoke", { p_token: token }).then(function (res) {
      if (res.ok) { stopPoll(); show("revoked"); }
      else { $("active-error").textContent = res.message || "That didn't work."; $("revoke-yes").disabled = false; }
    }).catch(function () { $("active-error").textContent = "No connection. Please try again."; $("revoke-yes").disabled = false; });
  });

  function wireCopy(btnId, inputId) {
    $(btnId).addEventListener("click", function () {
      var box = $(inputId);
      box.focus(); box.select();
      var done = function () { $(btnId).textContent = "Copied"; setTimeout(function () { $(btnId).textContent = "Copy"; }, 2000); };
      if (navigator.clipboard && navigator.clipboard.writeText) {
        navigator.clipboard.writeText(box.value).then(done, function () { try { document.execCommand("copy"); done(); } catch (e) {} });
      } else { try { document.execCommand("copy"); done(); } catch (e) {} }
    });
  }
  $("sc-url").value = C.supabaseUrl + "/rest/v1/rpc/client_forward_text?apikey=" + C.supabaseKey;
  $("sc-token").value = token;
  wireCopy("sc-url-copy", "sc-url");
  wireCopy("sc-token-copy", "sc-token");

  var ua = navigator.userAgent || "";
  if (/iPhone|iPad|iPod/i.test(ua)) { $("helper").hidden = true; }
  else if (/Android/i.test(ua)) { $("iphone").hidden = true; }

  $("helper-download").href = C.helperUrl;
  $("helper-connect").href = "tricksterhelper://connect?t=" + encodeURIComponent(token);

  if (!token || token.length < 20) { show("invalid"); return; }
  load(true).catch(function () { show("invalid"); });
})();

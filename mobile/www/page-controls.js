'use strict';

// Injected by the APK after a same-origin load; desktop and server files stay untouched.
function starweaveInstallPageControls(serverUrl, androidNotifications) {
  if (window.starweaveMobileControlsInstalled) return;
  var bridge = window.starweaveNative || window.cordova_iab ||
    (window.webkit && window.webkit.messageHandlers && window.webkit.messageHandlers.cordova_iab);
  if (!bridge || typeof bridge.postMessage !== 'function') return;
  window.starweaveMobileControlsInstalled = true;
  if (androidNotifications && window.starweaveTaskNotificationState) {
    window.starweaveTaskNotification = function (action, payload) {
      bridge.postMessage(JSON.stringify({type: 'starweave-task-notification', action: action, payload: payload}));
    };
    window.starweaveTaskNotification('status');
  }
  // Bytes stay in this authenticated WebView; the native picker receives no URL or cookies.
  var pendingSave = null, saveSequence = 0;
  window.starweaveCompleteSave = function (id, error, result) {
    if (!pendingSave || pendingSave.id !== id) return;
    var pending = pendingSave; pendingSave = null;
    if (error) pending.reject(new Error(error)); else pending.resolve(result || {});
  };
  window.starweaveSaveFile = function (blob, fileName) {
    if (pendingSave) return Promise.reject(new Error('已有文件正在保存'));
    if (!blob || blob.size > 20 * 1024 * 1024) return Promise.reject(new Error('文件超过 20 MiB'));
    return new Promise(function (resolve, reject) {
      var id = Date.now() + '-' + (++saveSequence) + '-' + Math.random().toString(36).slice(2), reader = new FileReader();
      pendingSave = {id: id, resolve: resolve, reject: reject};
      reader.onerror = function () { window.starweaveCompleteSave(id, '读取下载内容失败'); };
      reader.onload = function () {
        try {
          bridge.postMessage(JSON.stringify({type: 'starweave-save-file', id: id,
            fileName: String(fileName || 'download').replace(/[\\/\x00-\x1f]/g, '_').slice(0, 180),
            mediaType: blob.type || 'application/octet-stream', contentBase64: String(reader.result).split(',')[1]}));
        } catch (error) { window.starweaveCompleteSave(id, '无法打开系统保存窗口'); }
      };
      reader.readAsDataURL(blob);
    });
  };
  // WebView cannot create browser tabs; forward link clicks through the limited bridge.
  function openExternal(value) {
    var url;
    try { url = new URL(value, window.location.href); } catch (_) { return false; }
    if (!/^(https?:|mailto:|tel:)$/.test(url.protocol) || url.username || url.password) return false;
    bridge.postMessage(JSON.stringify({type: 'starweave-open-external', url: url.href}));
    return true;
  }
  document.addEventListener('click', function (event) {
    var link = event.target.closest && event.target.closest('a[href]');
    if (!link || event.defaultPrevented || event.button > 0) return;
    var url;
    try { url = new URL(link.href, window.location.href); } catch (_) { return; }
    // Keep in-page anchors and normal application navigation inside the current view.
    if (url.origin === window.location.origin && url.pathname === window.location.pathname &&
        url.search === window.location.search && url.hash && !link.hasAttribute('download')) return;
    if (link.target === '_blank' || url.origin !== window.location.origin || link.hasAttribute('download') || /\.apk$/i.test(url.pathname)) {
      if (openExternal(url.href)) event.preventDefault();
    }
  });
  window.open = function (url) { openExternal(url); return null; };
  var section = document.getElementById('page-basic');
  var port = document.getElementById('cfgPort');
  var settingsBody = port && port.closest('.card-body');
  if (section && settingsBody && !document.getElementById('starweaveMobileSettings')) {
    var settings = document.createElement('div');
    settings.id = 'starweaveMobileSettings';
    settings.className = 'toggle-row';
    settings.innerHTML = '<div class="toggle-label" id="starweaveMobileServerLabel">服务地址</div><div class="field-group"><div class="field-row"><input id="starweaveMobileServer" readonly aria-labelledby="starweaveMobileServerLabel"><button type="button" class="btn btn-secondary btn-sm" id="starweaveMobileSwitch">更换服务地址</button></div></div>';
    settingsBody.appendChild(settings);
    document.getElementById('starweaveMobileServer').value = serverUrl || window.location.href;
    document.getElementById('starweaveMobileSwitch').addEventListener('click', function () {
      bridge.postMessage(JSON.stringify({type: 'starweave-switch-server'}));
    });
  }
  function syncTheme() {
    bridge.postMessage(JSON.stringify({type: 'starweave-theme', theme: document.documentElement.dataset.theme === 'dark' ? 'dark' : 'light'}));
  }
  syncTheme();
  new MutationObserver(syncTheme).observe(document.documentElement, {attributes: true, attributeFilter: ['data-theme']});

  var style = document.createElement('style');
  // Suppress WebView's rectangular tap overlay without removing keyboard focus or text selection.
  style.textContent = 'html{-webkit-tap-highlight-color:transparent}button:focus:not(:focus-visible),a:focus:not(:focus-visible),[role=button]:focus:not(:focus-visible){outline:none}button:enabled:active,a[href]:active,[role=button]:not([aria-disabled=true]):active{opacity:.78}' + '#starweaveMobileSettings{display:block}#starweaveMobileSettings .field-group{margin:8px 0 0}#starweaveMobileSettings .field-row{display:flex;flex-wrap:nowrap;gap:8px}#starweaveMobileSettings input{flex:1;min-width:0}#starweaveMobileSettings button{flex:0 0 auto;white-space:nowrap}';
  document.head.appendChild(style);
}

'use strict';

function normalizeServerUrl(value) {
  var url = new URL(value.trim());
  if (!/^https?:$/.test(url.protocol) || !url.hostname || url.username || url.password) {
    throw new Error('请填写 HTTP 或 HTTPS 服务地址，不要在地址中包含密码。');
  }
  return url.href;
}

var browser = null;
var pendingTaskNotification = null;
var browserLoaded = false;
var browserOrigin = '';
var ready = false;
var storageKey = 'starweave.serverUrl';
var input = document.getElementById('serverUrl');
var button = document.getElementById('connectButton');
var connectionStatus = document.getElementById('status');
var connectionForm = document.getElementById('connectionForm');

function connect() {
  if (!ready || browser) return;
  var url;
  try { url = normalizeServerUrl(input.value); }
  catch (error) { connectionForm.hidden = false; connectionStatus.textContent = error.message; return; }
  connectionStatus.textContent = '';
  try {
    // A separate WebView keeps server pages on their original origin, including
    // login cookies, relative APIs and event streams. No Cordova bridge is exposed.
    browser = cordova.InAppBrowser.open(url, '_blank',
      'location=no,fullscreen=no,hardwareback=yes,zoom=no,hidden=yes');
    browserOrigin = new URL(url).origin;
    browserLoaded = false;
    button.disabled = true;
    var current = browser;
    var timeout = setTimeout(function () {
      if (browser === current) {
        connectionStatus.textContent = '连接超时，请检查服务地址和手机网络。';
        current.close();
      }
    }, 30000);
    current.addEventListener('loadstart', function () {
      if (browser === current) browserLoaded = false;
    });
    current.addEventListener('loadstop', function (event) {
      if (browser !== current) return;
      clearTimeout(timeout);
      try { localStorage.setItem(storageKey, url); } catch (_) {}
      var sameOrigin = false;
      try { sameOrigin = new URL(event.url).origin === new URL(url).origin; } catch (_) {}
      if (sameOrigin) {
        var installControls = 'if(window.location.origin===' + JSON.stringify(browserOrigin) + ')('
          + starweaveInstallPageControls.toString() + ')(' + JSON.stringify(url) + ','
          + JSON.stringify(cordova.platformId === 'android') + ');';
        current.executeScript({code: installControls}, function () {
          if (browser !== current) return;
          browserLoaded = true;
          current.show();
          deliverTaskNotification(current, url);
        });
      } else current.show();
    });
    current.addEventListener('message', function (event) {
      if (browser !== current || !event.data) return;
      if (event.data.type === 'starweave-switch-server') current.close();
      else if (event.data.type === 'starweave-task-notification' && cordova.platformId === 'android') {
        var notification = event.data;
        current.executeScript({code: 'window.location.origin;'}, function (origins) {
          if (browser !== current || !origins || origins[0] !== browserOrigin) return;
          var action = notification.action;
          if (['status', 'enable', 'show'].indexOf(action) < 0) return;
          var args = action === 'show' ? [notification.payload || {}, url] : [];
          cordova.exec(function (state) {
            if (action === 'show' || browser !== current) return;
            current.executeScript({code: 'if(location.origin===' + JSON.stringify(browserOrigin)
              + '&&window.starweaveTaskNotificationState)window.starweaveTaskNotificationState('
              + JSON.stringify(state) + ');'}, function () {});
          }, function () {}, 'StarweaveTaskNotifications', action, args);
        });
      }
      else if (event.data.type === 'starweave-save-file') {
        var message = event.data;
        current.executeScript({code: 'window.location.origin;'}, function (origins) {
          if (browser !== current || !origins || origins[0] !== browserOrigin) return;
          function complete(error, result) {
            if (browser !== current) return;
            var code = '(function(){if(window.location.origin===' + JSON.stringify(browserOrigin)
              + '&&window.starweaveCompleteSave)window.starweaveCompleteSave('
              + JSON.stringify(String(message.id)) + ',' + JSON.stringify(error || null) + ',' + JSON.stringify(result || {}) + ');})();';
            current.executeScript({code: code}, function () {});
          }
          if (typeof message.contentBase64 !== 'string' || message.contentBase64.length > 27962028
              || message.contentBase64.length % 4 !== 0 || /[^A-Za-z0-9+/=]/.test(message.contentBase64)) {
            complete('文件数据无效或超过 20 MiB'); return;
          }
          cordova.exec(function (result) { complete(null, result); }, function (error) {
            complete(typeof error === 'string' ? error : '保存失败，请确认客户端已更新');
          }, 'StarweaveFileSave', 'save', [String(message.fileName || 'download'), String(message.mediaType || 'application/octet-stream'), message.contentBase64]);
        });
      }
      else if (event.data.type === 'starweave-open-external') {
        // A different-origin page must not gain native link-opening privileges.
        current.executeScript({code: 'window.location.origin;'}, function (origins) {
          if (browser === current && origins && origins[0] === browserOrigin) openSystemLink(event.data.url);
        });
      }
    });
    current.addEventListener('download', function (event) {
      if (browser === current && event && /^https?:/i.test(event.url || '')) openSystemLink(event.url);
    });
    current.addEventListener('loaderror', function (event) {
      if (browser !== current) return;
      clearTimeout(timeout);
      connectionStatus.textContent = '无法打开服务，请检查地址、网络和证书。' + (event.message ? '（' + event.message + '）' : '');
      current.close();
    });
    current.addEventListener('exit', function () {
      clearTimeout(timeout);
      if (browser === current) { browser = null; browserOrigin = ''; }
      button.disabled = false;
      connectionForm.hidden = false;
    });
  } catch (error) {
    browser = null;
    browserOrigin = '';
    button.disabled = false;
    connectionForm.hidden = false;
    connectionStatus.textContent = '连接失败：' + error.message;
  }
}

function deliverTaskNotification(current, server) {
  var target = pendingTaskNotification;
  if (!target || !browserLoaded || current !== browser || target.server !== server) return;
  var code = '(function(){if(location.origin!==' + JSON.stringify(browserOrigin) + ')return false;'
    + 'var instance=' + JSON.stringify(target.instanceId) + ',task=' + JSON.stringify(target.taskId) + ';'
    + 'if(window.openTaskNotification&&window.taskNotificationReady){window.openTaskNotification(instance,task);return true;}'
    + 'if(window.consumeTaskNotificationLink){location.hash=new URLSearchParams({instance:instance,page:"tasks",mine:"1",task:task});return true;}'
    + 'return false;})()';
  current.executeScript({code: code}, function (results) {
    if (browser === current && pendingTaskNotification === target && results && results[0]) pendingTaskNotification = null;
  });
}

// Only explicitly supported URL schemes cross into the system browser/app.
function openSystemLink(value) {
  try {
    var url = new URL(value);
    if (!/^(https?:|mailto:|tel:)$/.test(url.protocol) || url.username || url.password) return;
    cordova.InAppBrowser.open(url.href, '_system');
  } catch (_) {}
}

// Cordova lifecycle belongs to the launcher WebView; relay it to the same-origin server page.
function notifyServerLifecycle(type) {
  var current = browser;
  if (!current || !browserOrigin) return;
  var code = '(function(){if(window.location.origin===' + JSON.stringify(browserOrigin) + '){window.dispatchEvent(new Event(' + JSON.stringify(type) + '));}})();';
  try { current.executeScript({code: code}, function () {}); } catch (_) {}
}
document.addEventListener('pause', function () { notifyServerLifecycle('starweave:pause'); });
document.addEventListener('resume', function () { notifyServerLifecycle('starweave:resume'); });

document.getElementById('connectionForm').addEventListener('submit', function (event) {
  event.preventDefault();
  connect();
});
document.addEventListener('deviceready', function () {
  ready = true;
  button.disabled = false;
  try { input.value = localStorage.getItem(storageKey) || ''; } catch (_) {}
  if (cordova.platformId === 'android') {
    cordova.exec(function (target) {
      if (!target || !input.value || target.server !== input.value) return;
      pendingTaskNotification = target;
      if (browser) deliverTaskNotification(browser, normalizeServerUrl(input.value));
      else connect();
    }, function () {}, 'StarweaveTaskNotifications', 'listen', []);
  }
  if (input.value) connect();
  else connectionForm.hidden = false;
});
document.addEventListener('backbutton', function () {
  if (browser) browser.close();
  else navigator.app.exitApp();
});

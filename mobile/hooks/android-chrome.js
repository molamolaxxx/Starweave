'use strict';
const fs = require('node:fs');
const path = require('node:path');

// Apply the version-checked Starweave WebView changes on every prepare.
module.exports = function (context) {
  const file = path.join(context.opts.projectRoot, 'platforms/android/app/src/main/java/org/apache/cordova/inappbrowser/InAppBrowser.java');
  if (!fs.existsSync(file)) return;
  const upstream = path.join(context.opts.projectRoot, 'node_modules/cordova-plugin-inappbrowser/src/android/InAppBrowser.java');
  const version = require(path.join(context.opts.projectRoot, 'node_modules/cordova-plugin-inappbrowser/package.json')).version;
  if (version !== '6.0.0') throw new Error('Review Android window customization before changing InAppBrowser version.');
  let source = fs.readFileSync(upstream, 'utf8');
  function replaceOnce(from, to) {
    if (source.split(from).length !== 2) throw new Error('InAppBrowser source changed: Android window customization does not match.');
    source = source.replace(from, to);
  }
  replaceOnce('import android.webkit.WebViewClient;', `import android.webkit.WebViewClient;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;`);
  replaceOnce('import org.json.JSONObject;', 'import org.json.JSONArray;\nimport org.json.JSONObject;');
  // _system opens share this plugin instance with the live IAB. Preserve its event owner.
  replaceOnce('            this.callbackContext = callbackContext;', '            // Assigned below only for a managed WebView.');
  replaceOnce('            final String target = t;', `            final String target = t;
            if (!SYSTEM.equals(target)) this.callbackContext = callbackContext;`);
  replaceOnce('    private InAppBrowserDialog dialog;', `    private InAppBrowserDialog dialog;

    private void applyStarweaveSystemBars(final boolean dark) {
        cordova.getActivity().runOnUiThread(new Runnable() {
            @Override public void run() {
                if (dialog == null || dialog.getWindow() == null) return;
                Window window = dialog.getWindow();
                window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN
                        | WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                        | WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
                window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
                int color = android.graphics.Color.parseColor(dark ? "#0b1020" : "#f5f5fc");
                window.setStatusBarColor(color);
                window.setNavigationBarColor(!dark && android.os.Build.VERSION.SDK_INT < 26
                        ? android.graphics.Color.parseColor("#0b1020") : color);
                int flags = dark ? 0 : android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (!dark && android.os.Build.VERSION.SDK_INT >= 26) flags |= android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                window.getDecorView().setSystemUiVisibility(flags);
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    window.setStatusBarContrastEnforced(false);
                    window.setNavigationBarContrastEnforced(false);
                }
                window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            }
        });
    }`);
  replaceOnce('                dialog.setCancelable(true);', '                applyStarweaveSystemBars(true);\n                dialog.setCancelable(true);');
  const bridgeStart = source.indexOf('                // Add postMessage interface');
  const bridgeEnd = source.indexOf('                String overrideUserAgent', bridgeStart);
  if (bridgeStart < 0 || bridgeEnd < 0) throw new Error('InAppBrowser message bridge source changed.');
  source = source.slice(0, bridgeStart) + `                settings.setMediaPlaybackRequiresUserGesture(mediaPlaybackRequiresUserGesture);
                String origin = starweaveOrigin(url);
                if (origin != null && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                    WebViewCompat.addWebMessageListener(inAppWebView, "starweaveNative",
                            java.util.Collections.singleton(origin),
                            (view, message, sourceOrigin, isMainFrame, reply) -> {
                                if (!isMainFrame || view != inAppWebView || dialog == null
                                        || !origin.equals(starweaveOrigin(view.getUrl()))) return;
                                handleStarweaveMessage(message.getData());
                            });
                } else {
                    // The server detects this legacy name and keeps preview scripts disabled.
                    final WebView legacyView = inAppWebView;
                    class LegacyBridge {
                        @JavascriptInterface
                        public void postMessage(String data) {
                            cordova.getActivity().runOnUiThread(() -> {
                                if (legacyView == inAppWebView && dialog != null
                                        && origin != null && origin.equals(starweaveOrigin(legacyView.getUrl()))) {
                                    handleStarweaveMessage(data);
                                }
                            });
                        }
                    }
                    inAppWebView.addJavascriptInterface(new LegacyBridge(), "cordova_iab");
                }

` + source.slice(bridgeEnd);
  replaceOnce('    private void sendUpdate(JSONObject obj, boolean keepCallback) {', `    private static String starweaveOrigin(String url) {
        if (url == null) return null;
        Uri uri = Uri.parse(url);
        String scheme = uri.getScheme();
        if (!"http".equals(scheme) && !"https".equals(scheme)) return null;
        if (uri.getHost() == null || uri.getUserInfo() != null) return null;
        return scheme + "://" + uri.getEncodedAuthority();
    }

    private void handleStarweaveMessage(String data) {
        if (data == null) return;
        try {
            JSONObject message = new JSONObject(data);
            switch (message.optString("type")) {
                case "starweave-theme":
                    applyStarweaveSystemBars("dark".equals(message.optString("theme")));
                    return;
                case "starweave-switch-server":
                case "starweave-save-file":
                case "starweave-open-external":
                case "starweave-task-notification":
                    JSONObject event = new JSONObject();
                    event.put("type", MESSAGE_EVENT);
                    event.put("data", message);
                    sendUpdate(event, true);
                    return;
                default:
                    return;
            }
        } catch (JSONException ex) {
            LOG.w(LOG_TAG, "Invalid Starweave message");
        }
    }

    private void sendUpdate(JSONObject obj, boolean keepCallback) {`);
  replaceOnce('            injectDeferredObject("window.webkit={messageHandlers:{cordova_iab:cordova_iab}}", null);',
    '            injectDeferredObject("if(window.cordova_iab)window.webkit={messageHandlers:{cordova_iab:window.cordova_iab}}", null);');
  replaceOnce('            return shouldOverrideUrlLoading(request.getUrl().toString(), request.getMethod());', `            if (!request.isForMainFrame()) {
                // Keep subframe navigations away from Android intents and downloads.
                String target = request.getUrl().toString();
                return !("about:blank".equals(target) || "about:srcdoc".equals(target));
            }
            return shouldOverrideUrlLoading(request.getUrl().toString(), request.getMethod());`);
  replaceOnce('                inAppWebView.setWebChromeClient(new InAppChromeClient(thatWebView) {', `                inAppWebView.setWebChromeClient(new InAppChromeClient(thatWebView) {
                    @Override
                    public boolean onJsPrompt(WebView view, String pageUrl, String message, String defaultValue,
                                              android.webkit.JsPromptResult result) {
                        // Execute-script results use evaluateJavascript callbacks, not page prompts.
                        if (defaultValue == null || !defaultValue.startsWith("gap")) return false;
                        result.cancel();
                        return true;
                    }

                    @Override
                    public void onPermissionRequest(android.webkit.PermissionRequest request) {
                        String origin = starweaveOrigin(url);
                        if (origin != null && origin.equals(starweaveOrigin(request.getOrigin().toString()))) {
                            super.onPermissionRequest(request);
                        } else {
                            request.deny();
                        }
                    }

                    @Override
                    public void onGeolocationPermissionsShowPrompt(String requestOrigin,
                            android.webkit.GeolocationPermissions.Callback callback) {
                        String origin = starweaveOrigin(url);
                        callback.invoke(requestOrigin, origin != null && origin.equals(starweaveOrigin(requestOrigin)), false);
                    }
`);
  const scriptStart = source.indexOf('        else if (action.equals("injectScriptCode"))');
  const scriptEnd = source.indexOf('        else if (action.equals("injectScriptFile"))', scriptStart);
  if (scriptStart < 0 || scriptEnd < 0) throw new Error('InAppBrowser script injection source changed.');
  source = source.slice(0, scriptStart) + `        else if (action.equals("injectScriptCode")) {
            String code = args.getString(0);
            if (!args.getBoolean(1)) {
                injectDeferredObject(code, null);
            } else {
                final WebView view = inAppWebView;
                String script = "(function(){try{return [eval(" + JSONObject.quote(code)
                        + ")];}catch(error){return [];}})()";
                cordova.getActivity().runOnUiThread(() -> {
                    if (view == null || view != inAppWebView || dialog == null) {
                        callbackContext.success(new JSONArray());
                        return;
                    }
                    view.evaluateJavascript(script, value -> {
                        try {
                            callbackContext.success(new JSONArray(value));
                        } catch (JSONException | NullPointerException ex) {
                            callbackContext.success(new JSONArray());
                        }
                    });
                });
            }
        }
` + source.slice(scriptEnd);
  fs.writeFileSync(file, source);
  const app = path.join(context.opts.projectRoot, 'platforms/android/app/src/main');
  fs.copyFileSync(path.join(context.opts.projectRoot, 'src/android/StarweaveTaskNotifications.java'),
    path.join(app, 'java/com/mola/starweave/StarweaveTaskNotifications.java'));
};

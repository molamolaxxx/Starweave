const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const http = require('node:http');
const path = require('node:path');
const {chromium} = require('playwright');

const root = path.resolve(__dirname, '../../main/resources/configui');
const assetPath = '/assets/js/starweave.js';

test('HTML preview runs inline scripts in an isolated frame when the host has no legacy native bridge', async () => {
  const blockedRequests = [];
  const server = http.createServer((request, response) => {
    if (request.url.startsWith('/preview-probe/')) blockedRequests.push(request.url);
    if (request.url === assetPath) {
      response.setHeader('Content-Type', 'application/javascript');
      return response.end(fs.readFileSync(path.join(root, assetPath)));
    }
    response.setHeader('Content-Type', 'text/html');
    response.end(fs.readFileSync(path.join(root, 'index.html')));
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const origin = process.env.STARWEAVE_PREVIEW_SMOKE_ORIGIN || 'http://127.0.0.1:' + server.address().port;
  const browser = await chromium.launch({
    executablePath: process.env.CHROME_BIN || '/usr/bin/google-chrome',
    headless: true,
    args: ['--no-sandbox', '--no-proxy-server', '--disable-features=HttpsUpgrades']
  });
  try {
    for (const platform of ['browser', 'android', 'legacy-android', 'ios']) {
      const scriptsAllowed = platform === 'browser' || platform === 'android';
      const page = await browser.newPage();
      await page.route(url => url.origin !== origin || url.pathname.startsWith('/api/'), route => route.abort());
      await page.route(url => url.pathname.startsWith('/preview-probe/'), route => {
        blockedRequests.push(route.request().url());
        return route.abort();
      });
      await page.route('**/assets/js/app.js', route => route.fulfill({body: ''}));
      const [asset] = await Promise.all([
        page.waitForResponse(response => new URL(response.url()).pathname === assetPath),
        page.goto(origin, {waitUntil: 'domcontentloaded'})
      ]);
      assert.equal(asset.status(), 200);

      await page.evaluate(platform => {
        if (platform === 'android') window.starweaveNative = {postMessage() {}};
        if (platform === 'legacy-android') window.cordova_iab = {postMessage() {}};
        if (platform === 'ios') window.webkit = {messageHandlers: {cordova_iab: {postMessage() {}}}};
        localStorage.setItem('preview-fixture', 'host');
        document.cookie = 'preview-fixture=host; path=/';
        document.getElementById('fileLinkPreviewDialog').classList.add('show');
        renderFileLinkHtml({content: `<!DOCTYPE html>
          <html lang="zh-CN"><head>
            <style>#preview-button { color: rgb(1, 2, 3); }</style>
            <link rel="stylesheet" href="/preview-probe/style.css">
            <script src="/preview-probe/script.js"></script>
          </head><body>
            <button id="preview-button" onclick="this.dataset.clicked='yes'">交互预览</button>
            <img src="/preview-probe/image.png" alt="">
            <script>
              const button = document.getElementById('preview-button');
              button.dataset.origin = self.origin;
              for (const [name, read] of Object.entries({
                host: () => parent.document.body,
                storage: () => localStorage.getItem('preview-fixture'),
                cookie: () => document.cookie,
                nativeBridge: () => parent.starweaveNative,
              })) {
                try { read(); button.dataset[name] = 'readable'; }
                catch (error) { button.dataset[name] = error.name; }
              }
              fetch('/preview-probe/api').catch(() => { button.dataset.fetch = 'blocked'; });
            </script>
          </body></html>`});
      }, platform);
      const iframe = page.locator('#fileLinkPreviewFrame');
      const button = page.frameLocator('#fileLinkPreviewFrame').locator('#preview-button');
      assert.equal(await iframe.getAttribute('sandbox'), scriptsAllowed ? 'allow-scripts' : '');
      assert.equal(await button.evaluate(el => getComputedStyle(el).color), 'rgb(1, 2, 3)');
      await button.click();
      if (scriptsAllowed) {
        assert.equal(await button.getAttribute('data-clicked'), 'yes');
        assert.equal(await button.getAttribute('data-origin'), 'null');
        for (const name of ['host', 'storage', 'cookie', 'native-bridge']) {
          assert.equal(await button.getAttribute('data-' + name), 'SecurityError');
        }
        assert.equal(await button.getAttribute('data-fetch'), 'blocked');
      } else {
        assert.equal(await button.getAttribute('data-origin'), null);
        assert.equal(await button.getAttribute('data-clicked'), null);
      }
      await page.close();
    }
    assert.deepEqual(blockedRequests, []);
  } finally {
    await browser.close();
    await new Promise(resolve => server.close(resolve));
  }
});

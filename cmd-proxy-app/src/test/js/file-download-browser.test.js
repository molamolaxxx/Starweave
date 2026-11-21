const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const http = require('node:http');
const {chromium} = require('playwright');
const root = path.resolve(__dirname, '../../main/resources/configui');
const controls = fs.readFileSync(path.resolve(__dirname, '../../../../mobile/www/page-controls.js'), 'utf8');
const markup = fs.readFileSync(path.join(root, 'index.html'), 'utf8').replace(/<script\b[^>]*>[\s\S]*?<\/script>/g, '').replace(/<link\b[^>]*>/g, '');
const binary = Buffer.from([80, 75, 0, 255, 13, 10]);
let largePng = Buffer.concat([Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=', 'base64'), Buffer.alloc(2 * 1024 * 1024)]);

test('browser and Android/iOS bridges download attachments and nonpreviewable links with target authentication', async () => {
  const requests = [];
  const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://local');
    if (!url.pathname.startsWith('/api/')) {res.setHeader('Content-Type', 'text/html');res.end(markup);return;}
    let raw = '';for await (const chunk of req) raw += chunk;
    requests.push({url, cookie: req.headers.cookie, body: raw && JSON.parse(raw)});
    if (req.headers.cookie !== 'environment=verified') {res.writeHead(401, {'Content-Type': 'application/json'});res.end(JSON.stringify({code: 'ENVIRONMENT_LOCKED', message: '请验证环境密码'}));return;}
    if (url.pathname.endsWith('file-preview')) {
      const body = JSON.parse(raw);
      if(body.target==='picture.bin'||body.target==='corrupt.png'){res.setHeader('Content-Type','application/json');res.end(JSON.stringify({accepted:true,data:{fileName:body.target,kind:'image',mediaType:'image/png',contentBase64:(body.target==='picture.bin'?largePng:binary).toString('base64'),bytesRead:largePng.length,truncated:false}}));return;}
      const code = body.target === 'missing.jar' ? 'FILE_NOT_FOUND' : body.target==='large.jar'?'FILE_TOO_LARGE':body.target==='legacy.txt'?'INVALID_ENCODING':body.target.endsWith('.jar') ? 'BINARY_FILE' : null;
      res.setHeader('Content-Type', 'application/json');
      res.end(JSON.stringify(code ? {accepted: false, code, message: code} : {accepted: true, data: {fileName: 'app.js', content: 'const test = 1;', mediaType: 'application/javascript'}}));return;
    }
    res.writeHead(200, {'Content-Type': 'application/octet-stream', 'Content-Disposition': "attachment; filename*=UTF-8''%E6%B5%8B%E8%AF%95.jar"});res.end(binary);
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const origin = 'http://127.0.0.1:' + server.address().port;
  const browser = await chromium.launch({executablePath: process.env.CHROME_BIN || '/usr/bin/google-chrome', headless: true, args: ['--no-sandbox']});
  try {
    const fixturePage=await browser.newPage();
    const png=await fixturePage.evaluate(()=>{const canvas=document.createElement('canvas');canvas.width=2400;canvas.height=1600;const ctx=canvas.getContext('2d');ctx.fillStyle='#7955dd';ctx.fillRect(0,0,2400,1600);return canvas.toDataURL('image/png').split(',')[1]});
    largePng=Buffer.concat([Buffer.from(png,'base64'),Buffer.alloc(2*1024*1024)]);await fixturePage.close();
    for (const platform of ['browser', 'android', 'ios']) for (const instance of ['', 'linux-target']) {
      const context = await browser.newContext({acceptDownloads: true,viewport:{width:platform==='browser'?1440:390,height:850}});
      await context.addCookies([{name: 'environment', value: 'verified', url: origin}]);
      const page = await context.newPage();await page.goto(origin);
      for(const name of ['base','resources','responsive','dark-theme'])await page.addStyleTag({path:path.join(root,'assets/css/'+name+'.css')});
      await page.addScriptTag({content: `var curInstance={instanceId:${JSON.stringify(instance)}},activePage='sessions',environmentGate={version:1,switching:false,recoveryRequired:false,requests:new Set()};var testSession={groupId:'g',sessionId:'s',generation:1};var notices=[];function showSnackbar(text){notices.push(text)}function showDialog(id){document.getElementById(id).classList.add('show')}function closeDialog(id){document.getElementById(id).classList.remove('show')}function syncEnvironmentGate(){}function esc(s){return String(s)}var fileLinkPreview={request:0,data:null,context:null};function starRequestId(){return 'test'};`});
      const core = fs.readFileSync(path.join(root, 'assets/js/core.js'), 'utf8');
      await page.addScriptTag({content: core.slice(core.indexOf('async function api('), core.indexOf('function envName('))});
      await page.addScriptTag({content: fs.readFileSync(path.join(root, 'assets/js/starweave.js'), 'utf8')});
      await page.addScriptTag({content: 'selectedStarSession=function(){return testSession};'});
      // Match production ordering: registry navigation is registered before resources.js.
      await page.addScriptTag({content: 'var genericDownloadNavigations=0;function ensureRegistryEnvironmentAccess(){genericDownloadNavigations++;return Promise.resolve(true)}'});
      const registry = fs.readFileSync(path.join(root, 'assets/js/registry.js'), 'utf8');
      await page.addScriptTag({content: registry.slice(registry.indexOf('// 下载链接不经过 fetch'))});
      await page.addScriptTag({content: fs.readFileSync(path.join(root, 'assets/js/resources.js'), 'utf8')});
      if (platform !== 'browser') {
        await page.evaluate(platform => {
          window.nativeFiles=[];
          const bridge={postMessage(raw){const msg=JSON.parse(raw);if(msg.type==='starweave-save-file'){nativeFiles.push(msg);setTimeout(()=>starweaveCompleteSave(msg.id,null,{}),0)}}};
          if(platform==='android')window.cordova_iab=bridge;else window.webkit={messageHandlers:{cordova_iab:bridge}};
        }, platform);
        await page.addScriptTag({content: controls.slice(0, controls.indexOf('  var section =')) + '\n}'});
        await page.evaluate(() => starweaveInstallPageControls());
      }
      async function download(action, expected=binary) {
        if(platform==='browser') {
          const wait=page.waitForEvent('download');await action();const dl=await wait;assert.equal(dl.suggestedFilename(),'测试.jar');assert.deepEqual(fs.readFileSync(await dl.path()),expected);
        } else {const before=await page.evaluate(()=>nativeFiles.length);await action();await page.waitForFunction(n=>nativeFiles.length>n,before);const msg=await page.evaluate(()=>nativeFiles.at(-1));assert.deepEqual(Buffer.from(msg.contentBase64,'base64'),expected);}
      }
      // Attachment links retain their original instance, while raw links use the selected session.
      await page.evaluate(instance => {const a=document.getElementById('starFileDownload');a.href='/api/starweave/v1/sessions/resources/download?groupId=g&sessionId=s&generation=1'+(instance?'&instance='+instance:'');a.style.display='inline-flex';},instance);
      await download(()=>page.evaluate(()=>document.getElementById('starFileDownload').click()));
      assert.equal(await page.evaluate(()=>genericDownloadNavigations),0,'protected downloads must not also navigate through the registry handler');
      for(const target of ['test.jar','large.jar','legacy.txt','app.js']) {
        await page.evaluate(target=>openFileLinkPreview({target,remote:false},false),target);
        assert.equal(await page.locator('#fileLinkDownloadButton').evaluate(el=>el.style.display),'inline-flex');
        await download(()=>page.evaluate(()=>downloadFileLinkPreview()));
      }
      await page.evaluate(()=>openFileLinkPreview({target:'picture.bin',remote:false},false));
      await page.waitForFunction(()=>document.querySelector('#fileLinkPreviewImage img')?.naturalWidth===2400);
      assert.equal(await page.locator('#fileLinkPreviewImage').evaluate(el=>el.hidden),false);
      assert.ok(await page.locator('#fileLinkPreviewImage img').evaluate(el=>{const image=el.getBoundingClientRect(),parent=el.parentNode.getBoundingClientRect();return image.width<=parent.width&&image.height<=parent.height}));
      assert.equal(await page.locator('#fileLinkPreviewSource').evaluate(el=>el.hidden),true);
      assert.equal(await page.locator('#fileLinkModeButton').evaluate(el=>el.style.display),'none');
      await page.evaluate(()=>openFileLinkPreview({target:'corrupt.png',remote:false},false));
      await page.waitForFunction(()=>document.getElementById('fileLinkPreviewImage').textContent.includes('图片无法解码'));
      assert.equal(await page.locator('#fileLinkDownloadButton').evaluate(el=>el.style.display),'inline-flex');
      await page.evaluate(()=>openFileLinkPreview({target:'missing.jar',remote:false},false));
      assert.equal(await page.locator('#fileLinkDownloadButton').evaluate(el=>el.style.display),'none');
      await page.evaluate(()=>openFileLinkPreview({target:'test.jar',remote:false},false));
      const count=requests.length;await page.evaluate(()=>{curInstance={instanceId:'different'};return downloadFileLinkPreview()});assert.equal(requests.length,count);
      // Download errors stay in the application and restore the button for retry.
      await context.clearCookies();await page.evaluate(()=>downloadSessionFile('/api/starweave/v1/sessions/resources/download',undefined,'bad',document.getElementById('starFileDownload')));
      assert.equal(await page.evaluate(()=>notices.at(-1)),'请验证环境密码');
      assert.equal(await page.locator('#starFileDownload').evaluate(el=>el.getAttribute('aria-disabled')),null);
      await context.close();
    }
    for(const request of requests.filter(r=>r.body&&r.url.pathname.endsWith('file-download'))) {
      assert.equal(request.cookie,'environment=verified');assert.equal(request.body.groupId,'g');assert.equal(request.body.sessionId,'s');assert.equal(request.body.generation,1);
    }
    assert.ok(requests.some(r=>r.url.searchParams.get('instance')==='linux-target'&&r.url.pathname.endsWith('file-download')));
  } finally {await browser.close();await new Promise(resolve=>server.close(resolve));}
});

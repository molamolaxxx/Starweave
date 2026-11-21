const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const http = require('node:http');
const {chromium} = require('playwright');
const root = path.resolve(__dirname, '../../main/resources/configui');
const markup = fs.readFileSync(path.join(root, 'index.html'), 'utf8').replace('<script src="/assets/js/app.js"></script>', '');
const server = http.createServer((req, res) => {
    const pathname = req.url.split('?')[0];
    if (!pathname.startsWith('/assets/')) { res.setHeader('Content-Type', 'text/html'); res.end(markup); return; }
    const file = path.join(root, pathname);
    if (!fs.existsSync(file)) { res.writeHead(404); res.end(); return; }
    res.setHeader('Content-Type', pathname.endsWith('.css') ? 'text/css' : pathname.endsWith('.js') ? 'application/javascript' : 'application/octet-stream');
    res.end(fs.readFileSync(file));
});
(async () => {
    await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
    const browser = await chromium.launch({executablePath: process.env.CHROME_BIN || '/usr/bin/google-chrome', headless: true, args: ['--no-sandbox']});
    let checks = 0;
    try {
        for (const width of [320, 390, 768, 860, 861, 1440]) for (const theme of ['light', 'dark']) {
            const page = await browser.newPage({viewport: {width, height: 900}});
            const errors = []; page.on('pageerror', e => errors.push(e.message));
            await page.goto(`http://127.0.0.1:${server.address().port}/`);
            await page.evaluate(theme => {
                document.documentElement.setAttribute('data-theme', theme);
                loadRobotModels = loadProviderVersions = function() {};
                config.robots = [];
                window.requests = []; window.createDelay = 0; window.failCreate = false;
                api = async function(url, options) {
                    requests.push({url, options});
                    let data;
                    if (url.startsWith('/api/check-dir')) {
                        const value = new URL(url, location.href).searchParams.get('path');
                        await new Promise(r => setTimeout(r, value === '/slow' ? 200 : 5));
                        data = value === '/available' ? {ok:true,code:'AVAILABLE',message:'目录可用'} : {ok:false,code:'NOT_FOUND',message:'目录不存在'};
                    } else if (url.startsWith('/api/create-dir')) {
                        await new Promise(r => setTimeout(r, createDelay));
                        const b = JSON.parse(options.body);
                        data = failCreate ? {ok:false,message:'同名文件或文件夹已存在'} : {ok:true,path:b.path || b.parent + '/' + b.name,message:'目录已创建，可使用'};
                    } else {
                        const value = new URL(url, location.href).searchParams.get('path') || '/home';
                        await new Promise(r => setTimeout(r, value === '/slow' ? 200 : 5));
                        data = value === '/bad' ? {path:value,parent:'/',error:'无法读取目录，请检查访问权限'} : {path:value,parent:'/',dirs:[]};
                    }
                    return {ok:true,json:async()=>data};
                };
                installEnvironmentGuards();
                openRobotDialog(-1);
            }, theme);
            // Edit and copy share the same dialog and must open without a filesystem check.
            assert.equal(await page.evaluate(() => {
                config.robots=[{name:'Test Agent',workDir:'/available',agentProvider:'JAVA_PI_ACP'}];
                openRobotDialog(0,'edit');
                const edit=document.getElementById('robotDialog').classList.contains('show');
                openRobotDialog(0,'copy');
                const copy=robotDialogMode==='copy'&&document.getElementById('robotDialog').classList.contains('show');
                const unblurred=getComputedStyle(document.getElementById('robotDialog')).backdropFilter==='none';
                config.robots=[];openRobotDialog(-1);
                return edit&&copy&&unblurred&&!requests.some(r=>r.url.startsWith('/api/check-dir'));
            }),true);
            const input = page.locator('#dWorkDir');
            await input.fill('/missing');
            assert.equal(await page.locator('#workDirFeedback').isHidden(), true);
            assert.equal(await page.evaluate(() => requests.filter(r => r.url.startsWith('/api/check-dir')).length), 0);
            await input.blur();
            await page.locator('.dir-create-link').waitFor();
            assert.match(await page.locator('#workDirFeedback').innerText(), /目录不存在/);
            if(width===390)await page.locator('.work-dir-field').screenshot({path:`/tmp/work-directory-${theme}.png`});
            assert.equal(await page.locator('#robotDialogSubmit').isEnabled(), true);
            // A previous response must never overwrite a newer input or a new dialog.
            await input.fill('/slow'); await input.blur();
            await input.fill('/available'); await input.blur();
            await page.waitForFunction(() => document.getElementById('workDirFeedback').textContent === '目录可用');
            await page.waitForTimeout(240);
            assert.equal(await page.locator('#workDirFeedback').innerText(), '目录可用');
            await input.fill('/missing'); await input.blur(); await page.locator('.dir-create-link').waitFor();
            await page.evaluate(() => { createDelay=450; failCreate=true; });
            await page.locator('.dir-create-link').click();
            await input.focus();await input.blur();
            await page.waitForTimeout(330);
            assert.equal(await page.locator('.dir-create-link').isDisabled(), true);
            assert.equal(await page.locator('.dir-create-link .button-loading-spinner').count(), 1);
            await page.waitForFunction(() => document.getElementById('workDirFeedback').textContent.includes('同名'));
            assert.equal(await input.inputValue(), '/missing');
            await page.evaluate(() => {createDelay=0;failCreate=false});
            await page.locator('.dir-create-link').click();
            await page.waitForFunction(() => document.getElementById('workDirFeedback').textContent === '目录已创建，可使用');
            const alignment = await page.locator('.work-dir-field').evaluate(field => {
                const a=field.querySelector('input').getBoundingClientRect(), b=field.querySelector('.work-dir-picker').getBoundingClientRect();
                return {aligned:Math.abs((a.top+a.bottom-b.top-b.bottom)/2)<1,inside:b.right<=innerWidth,feedbackBelow:field.querySelector('.dir-feedback').getBoundingClientRect().top>=a.bottom};
            });
            assert.deepEqual(alignment,{aligned:true,inside:true,feedbackBelow:true});
            await page.locator('.work-dir-picker').click();
            await page.waitForFunction(() => !document.getElementById('dirConfirmButton').disabled);
            assert.equal(await page.locator('#dirDialog').evaluate(el=>getComputedStyle(el).backdropFilter),'none');
            const header=await page.locator('.dir-path-bar').evaluate(el=>{
                const path=el.querySelector('#dirPath').getBoundingClientRect(),button=el.querySelector('button').getBoundingClientRect();
                const probe=document.createElement('div');probe.className='dir-path';probe.textContent='/original/path';probe.style.cssText='position:fixed;visibility:hidden;width:200px';document.body.appendChild(probe);
                const originalHeight=probe.getBoundingClientRect().height;probe.remove();
                return {sameRow:Math.abs((path.top+path.bottom-button.top-button.bottom)/2)<1,right:path.right<button.left,inside:button.right<=innerWidth,
                    siblings:el.querySelector('#dirPath').parentElement===el.querySelector('button').parentElement,
                    height:Math.abs(path.height-button.height)<1&&Math.abs(path.height-originalHeight)<1,
                    label:getComputedStyle(el.querySelector('.dir-new-label')).display!=='none',
                    compact:innerWidth>860||button.width===44};
            });
            assert.deepEqual(header,{sameRow:true,right:true,inside:true,siblings:true,height:true,label:width>860,compact:true});
            await page.locator('#dirNewButton').click();
            await page.locator('#dirNewName').fill('one/two');
            await page.locator('#dirCreateSubmit').click();
            assert.match(await page.locator('#dirCreateError').innerText(), /一级/);
            await page.locator('#dirNewName').fill('中文 new');
            if(width===390)await page.locator('#dirDialog .dialog').screenshot({path:`/tmp/create-directory-${theme}.png`});
            await page.evaluate(() => {createDelay=450;failCreate=true});
            await page.locator('#dirCreateSubmit').click();
            await page.waitForTimeout(330);
            assert.equal(await page.locator('#dirConfirmButton').isDisabled(), true);
            assert.equal(await page.locator('#dirCreateSubmit').isDisabled(), true);
            await page.waitForFunction(() => document.getElementById('dirCreateError').textContent.includes('同名'));
            assert.equal(await page.locator('#dirNewName').inputValue(), '中文 new');
            await page.evaluate(() => {createDelay=0;failCreate=false});
            await page.locator('#dirCreateSubmit').click();
            await page.waitForFunction(() => document.getElementById('dirPath').textContent.endsWith('/中文 new') && !document.getElementById('dirConfirmButton').disabled);
            assert.equal(await page.locator('#dirCreateForm').isHidden(), true);
            assert.equal(await input.inputValue(), '/missing');
            const empty = await page.locator('.dir-empty').evaluate(el => {
                const a=el.getBoundingClientRect(),children=[...el.children].map(x=>x.getBoundingClientRect());
                return {centerX:Math.abs((children[0].left+children[0].right-a.left-a.right)/2)<1,centerY:Math.abs((children[0].top+children[1].bottom-a.top-a.bottom)/2)<1};
            });
            assert.deepEqual(empty,{centerX:true,centerY:true});
            if (width===390) await page.locator('#dirDialog .dialog').screenshot({path:`/tmp/directory-picker-${theme}.png`});
            await page.locator('#dirConfirmButton').click();
            assert.equal(await input.inputValue(), '/missing/中文 new');
            assert.equal(await page.locator('#workDirFeedback').innerText(), '目录可用');
            // Browse response races and invalid directory guards.
            await page.evaluate(() => {openDirPicker('dWorkDir'); browseDir('/slow'); browseDir('/bad')});
            await page.waitForFunction(() => document.getElementById('dirPath').textContent === '/bad');
            await page.waitForTimeout(240);
            assert.equal(await page.locator('#dirPath').innerText(), '/bad');
            assert.equal(await page.locator('#dirConfirmButton').isDisabled(), true);
            assert.equal(await page.locator('#dirNewButton').isDisabled(), true);
            await page.evaluate(() => {closeDialog('dirDialog'); closeDialog('robotDialog');openRobotDialog(-1)});
            assert.equal(await page.locator('#workDirFeedback').isHidden(), true);
            // Long paths stay inside the dialog in narrow viewports.
            await page.evaluate(async () => {openDirPicker('dWorkDir');await browseDir('/'+'long-path/'.repeat(30));showDirCreate()});
            assert.equal(await page.locator('#dirDialog .dialog').evaluate(el=>el.scrollWidth<=el.clientWidth+1), true);
            assert.equal(await page.locator('#dirPath').evaluate(el=>{
                const style=getComputedStyle(el);return style.whiteSpace==='nowrap'&&style.textOverflow==='ellipsis'&&el.scrollWidth>el.clientWidth;
            }),true);
            if(width===390||width===1440)await page.locator('#dirDialog .dialog').screenshot({path:`/tmp/directory-path-${width}-${theme}.png`});
            // Closing during creation cannot reopen the old dialog or select the new folder.
            await page.locator('#dirNewName').fill('cancelled-selection');
            await page.evaluate(() => {createDelay=80;createPickerDirectory();closeDialog('dirDialog')});
            await page.waitForFunction(() => !dirCreating);
            assert.equal(await page.locator('#dirDialog').isVisible(),false);
            assert.equal(await input.inputValue(), '');
            // Shared provider-home picker uses the same flow without changing work directory feedback.
            await page.evaluate(async () => {document.getElementById('dCodexHome').value='/codex';openDirPicker('dCodexHome');await browseDir('/codex');confirmDir()});
            assert.equal(await page.locator('#dCodexHome').inputValue(),'/codex');
            assert.equal(await page.locator('#workDirFeedback').isHidden(),true);
            // Remote SDK directories explain the restriction and never browse the local environment.
            await page.evaluate(()=>{
                config.robots=[{name:'Remote SDK',workDir:'/remote/workspace',agentProvider:'REMOTE_STARCORE_ACP',remotePlatform:'JAVA'}];
                closeDialog('dirDialog');openRobotDialog(0);requests=[];
            });
            assert.equal(await input.getAttribute('readonly'),'');
            const picker=page.locator('.work-dir-picker');
            assert.equal(await picker.evaluate(el=>el.disabled),false);
            assert.equal(await picker.getAttribute('aria-disabled'),'true');
            assert.match(await picker.getAttribute('title'),/SDK/);
            await picker.click({force:true});
            await page.waitForFunction(()=>document.getElementById('workDirFeedback').textContent.includes('SDK'));
            assert.equal(await page.locator('#dirDialog').isVisible(),false);
            assert.equal(await page.evaluate(()=>requests.filter(r=>/browse-dir|check-dir|create-dir/.test(r.url)).length),0);
            await picker.focus();await page.keyboard.press('Enter');
            assert.match(await page.locator('#workDirFeedback').innerText(),/远程应用/);
            // Browser starcores keep their existing host-directory picker.
            await page.evaluate(()=>{config.robots[0].remotePlatform='BROWSER';openRobotDialog(0)});
            assert.equal(await picker.getAttribute('aria-disabled'),null);
            assert.equal(await input.getAttribute('readonly'),null);
            await picker.click();
            await page.waitForFunction(()=>!document.getElementById('dirConfirmButton').disabled);
            assert.equal(await page.locator('#dirDialog').isVisible(),true);
            assert.deepEqual(errors, []);
            await page.close(); checks++;
        }
        console.log(`PASS: ${checks} viewport/theme cases; blur checks, stale responses, create/retry/loading, picker states, alignment and long paths`);
    } finally {await browser.close();await new Promise(resolve=>server.close(resolve));}
})().catch(e=>{console.error(e);process.exitCode=1;server.close()});

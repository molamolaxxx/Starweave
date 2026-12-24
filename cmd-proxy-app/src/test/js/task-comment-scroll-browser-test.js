const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const http = require('node:http');
const { chromium } = require('playwright');
const root = process.env.CONFIGUI_ROOT || path.resolve(__dirname, '../../main/resources/configui');
const markup = fs.readFileSync(path.join(root, 'index.html'), 'utf8')
    .replace(/<script[^>]*src="https?:[^>]*><\/script>/g, '')
    .replace(/<link[^>]*href="https?:[^>]*>/g, '')
    .replace('<script src="/assets/js/app.js"></script>', '');
const server = http.createServer((req, res) => {
    if (req.url.startsWith('/assets/')) {
        const file = path.join(root, req.url.split('?')[0]);
        res.setHeader('Content-Type', file.endsWith('.css') ? 'text/css' : 'application/javascript');
        let body = fs.readFileSync(file, 'utf8');
        if (file.endsWith('.css') && req.url.includes('legacy=1')) body = body.replace(/[^{};]+:[^{};]*dvh[^{};]*(?:;|(?=\}))/g, '');
        res.end(body);
    } else { res.setHeader('Content-Type', 'text/html'); res.end(markup); }
});
(async () => {
    await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
    const browser = await chromium.launch({ executablePath: process.env.CHROME_BIN || '/usr/bin/google-chrome', headless: true, args: ['--no-sandbox'] });
    try {
        for (const mode of ['edit', 'view']) for (const profile of [{width: 393}, {width: 393, legacy: true}, {width: 1440}]) {
            const {width, legacy = false} = profile;
            const page = await browser.newPage({ viewport: { width, height: 750 }, hasTouch: width < 860 });
            if (legacy) await page.route('**/*.css', route => route.continue({url: route.request().url() + '?legacy=1'}));
            await page.goto('http://127.0.0.1:' + server.address().port);
            await page.evaluate(mode => {
                resetTaskEditor(mode);
                taskEditor.comments = [{authorName: 'Tester', contentMarkdown:
                    '| Area | Status | Very wide detailed explanation column for horizontal scrolling | Other details |\n' +
                    '| --- | --- | --- | --- |\n' + '| CPU | OK | ' + 'long content '.repeat(30) + ' | details |\n' +
                    '| Storage | OK | many details | more details |\n\n' + 'Long report paragraph.\n\n'.repeat(45) +
                    'End of comment.'}];
                renderTaskComments();
                showDialog('taskDialog');
                setTaskDialogTab('activity');
            }, mode);
            const pane = page.locator('#taskActivityPane');
            const table = pane.locator('.markdown-table-wrap');
            if (width >= 860) {
                const comments = pane.locator('#taskComments');
                assert.ok(await table.evaluate(el => el.scrollWidth > el.clientWidth));
                await comments.hover();
                await page.mouse.wheel(0, 500);
                await page.waitForFunction(() => document.getElementById('taskComments').scrollTop > 30);
                await page.close();
                console.log('PASS desktop task comments wheel: ' + mode);
                continue;
            }
            const geometry = await pane.evaluate(el => {
                const wrap = el.querySelector('.markdown-table-wrap');
                return { height: el.clientHeight, scrollable: el.scrollHeight > el.clientHeight,
                    fits: el.scrollWidth <= el.clientWidth + 1, tableScrolls: wrap.scrollWidth > wrap.clientWidth };
            });
            assert.ok(geometry.height > 100 && geometry.scrollable && geometry.fits && geometry.tableScrolls, JSON.stringify(geometry));
            const rect = await table.boundingBox();
            const cdp = await page.context().newCDPSession(page);
            const x = rect.x + Math.min(rect.width / 2, 140);
            const y = rect.y + Math.min(rect.height - 5, 56);
            async function swipe(dx, dy) {
                await cdp.send('Input.dispatchTouchEvent', {type: 'touchStart', touchPoints: [{x, y}]});
                for (let i = 1; i <= 6; i++) await cdp.send('Input.dispatchTouchEvent',
                    {type: 'touchMove', touchPoints: [{x: x + dx * i, y: y + dy * i}]});
                await cdp.send('Input.dispatchTouchEvent', {type: 'touchEnd', touchPoints: []});
            }
            await swipe(-15, 0);
            await page.waitForFunction(() => document.querySelector('#taskActivityPane .markdown-table-wrap').scrollLeft > 30);
            await swipe(0, -15);
            await page.waitForFunction(() => document.getElementById('taskActivityPane').scrollTop > 30);
            await cdp.detach();
            await pane.evaluate(el => {el.scrollTop = el.scrollHeight;});
            assert.equal(await pane.locator('.task-comment-compose').isVisible(), mode === 'edit');
            assert.ok(await pane.evaluate(el => el.scrollTop > 0));
            await page.close();
            console.log('PASS task comments scroll from Markdown table: ' + mode + ', legacy=' + legacy);
        }
    } finally { await browser.close(); await new Promise(resolve => server.close(resolve)); }
})().catch(err => { console.error(err); process.exitCode = 1; });

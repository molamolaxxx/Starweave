const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const http = require('node:http');
const {chromium} = require('playwright');
const root = path.resolve(__dirname, '../../main/resources/configui');
const markup = fs.readFileSync(path.join(root, 'index.html'), 'utf8')
    .replace('<script src="/assets/js/app.js"></script>', '');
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
        for (const width of [320, 390, 1440]) for (const theme of ['light', 'dark']) {
            const page = await browser.newPage({viewport: {width, height: 1000}});
            const errors = [];
            page.on('pageerror', e => errors.push(e.message));
            await page.goto(`http://127.0.0.1:${server.address().port}/`);
            await page.evaluate(theme => {
                document.documentElement.setAttribute('data-theme', theme);
                document.querySelectorAll('.page-section').forEach(node => node.classList.remove('active'));
                document.getElementById('page-basic').classList.add('active');
                renderProviderOptions = renderChatters = renderChannels = renderExternalTaskApis = renderAgentGateways = renderRobots = renderMcpAuth = function() {};
                config = {configUi: {port: 10528}, robots: [], channels: [], externalTaskApis: [], agentGateways: []};
                render();
            }, theme);
            assert.deepEqual(await page.locator('.agent-message-setting').evaluate(row => {
                const style = getComputedStyle(row.querySelector('label'));
                const other = getComputedStyle(row.closest('.card-body').querySelector('.toggle-label'));
                return {card: row.closest('.card').querySelector('h2').textContent,
                    sameFont: style.font === other.font, sameColor: style.color === other.color,
                    standardRow: row.classList.contains('toggle-row')};
            }), {card: '管理页面', sameFont: true, sameColor: true, standardRow: true});
            const select = page.locator('#cfgTalkToBusyMode');
            assert.equal(await select.inputValue(), 'QUEUE');
            await select.selectOption('INTERRUPT');
            assert.equal(await page.evaluate(() => dirty), true);
            assert.equal(await page.evaluate(async () => {
                window.savedConfig = null;
                api = async (url, options) => { savedConfig = JSON.parse(options.body); return {json: async () => ({ok: true})}; };
                const saved = await saveConfig(true);
                return saved && savedConfig.talkTo.busyMode === 'INTERRUPT' && !dirty;
            }), true);
            const visual = await page.locator('.agent-message-setting').evaluate(row => {
                const label = row.querySelector('label'), select = row.querySelector('select');
                const a = label.parentElement.getBoundingClientRect(), b = select.getBoundingClientRect(), r = row.getBoundingClientRect();
                const style = getComputedStyle(select), rootStyle = getComputedStyle(document.documentElement);
                const probe = document.createElement('span'); probe.style.color = rootStyle.getPropertyValue('--sw-text'); row.appendChild(probe);
                const text = getComputedStyle(probe).color; probe.remove();
                return {sameLine: Math.abs((a.top + a.bottom) / 2 - (b.top + b.bottom) / 2) < 2,
                    right: Math.abs(b.right - r.right) < 1, separate: a.right <= b.left,
                    touch: b.height >= 44, inside: r.left >= 0 && r.right <= innerWidth,
                    themed: style.color === text, options: [...select.options].map(x => x.textContent),
                    label: label.textContent, descriptionCount: row.querySelectorAll('.toggle-desc').length,
                    description: row.querySelector('.toggle-desc').textContent};
            });
            assert.deepEqual(visual, {sameLine: true, right: true, separate: true, touch: true, inside: true, themed: true,
                options: ['排队', '打断'], label: '忙碌时收到 Agent 来信', descriptionCount: 1, description: '决定其他 Agent 来信的处理时机：等待当前轮次结束，或打断当前轮次后处理。'});
            await page.evaluate(() => { config.talkTo = {busyMode: 'QUEUE'}; render(); });
            assert.equal(await select.inputValue(), 'QUEUE');
            assert.deepEqual(errors, []);
            if (width === 390 && theme === 'dark') await page.locator('.agent-message-setting').screenshot({path: '/tmp/talkto-setting-mobile-dark.png'});
            await page.close(); checks++;
        }
        console.log(`PASS: ${checks} mobile/desktop/theme cases; default, save, dirty state and environment value rendering`);
    } finally { await browser.close(); await new Promise(resolve => server.close(resolve)); }
})().catch(error => { console.error(error); process.exitCode = 1; server.close(); });

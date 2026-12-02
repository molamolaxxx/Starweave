const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { chromium } = require('playwright');

const root = path.resolve(__dirname, '../../main/resources/configui');
const html = fs.readFileSync(path.join(root, 'index.html'), 'utf8')
    .replace(/<script[^>]*src="https?:[^>]*><\/script>/g, '')
    .replace(/<link[^>]*href="https?:[^>]*>/g, '')
    .replace('<script src="/assets/js/app.js"></script>', '');

(async () => {
    const browser = await chromium.launch({
        executablePath: process.env.CHROME_BIN || '/usr/bin/google-chrome',
        args: ['--no-sandbox']
    });
    try {
        for (const [width, height, theme] of [[1440, 900, 'light'], [390, 560, 'dark']]) {
            const page = await browser.newPage({viewport:{width,height}, hasTouch:width < 520});
            page.setDefaultTimeout(5000);
            const errors = [];
            const failedRequests = [];
            const saves = [];
            const tools = Array.from({length:120}, (_, index) => 'tool_'+String(index).padStart(3,'0'));
            let saveGate;
            let failNextSave = false;
            let servers = [
                {serverId:'many', tools, authEnabled:true, requiredToolNames:[tools[0]], editVersion:'original'},
                {serverId:'legacy', tools:['legacy_tool'], authEnabled:true, editVersion:'legacy'},
                {serverId:'empty', tools:[]},
                {serverId:'off', tools:['first_tool'], editVersion:'off'}
            ];
            page.on('pageerror', error => errors.push(error.message));
            page.on('response', response => {
                if (!response.ok()) failedRequests.push(response.status()+' '+response.url());
            });
            await page.route('http://configui.test/**', async route => {
                const request = route.request();
                const pathname = new URL(request.url()).pathname;
                if (pathname.startsWith('/assets/')) return route.fulfill({path:path.join(root,pathname)});
                if (pathname === '/api/registry/access') return route.fulfill({json:{authenticated:true}});
                if (pathname.endsWith('/servers')) return route.fulfill({json:{servers}});
                if (pathname.endsWith('/principals')) {
                    return route.fulfill({json:{principals:[{principalId:'known', displayName:'企微用户'}]}});
                }
                if (pathname.endsWith('/policies')) {
                    const policy = request.postDataJSON();
                    saves.push(policy);
                    if (saveGate) await saveGate;
                    if (failNextSave) {
                        failNextSave = false;
                        return route.fulfill({status:400,json:{message:'测试写入失败'}});
                    }
                    const index = servers.findIndex(server => server.serverId === policy.serverId);
                    if (servers[index].editVersion !== policy.expectedVersion) {
                        return route.fulfill({status:409,json:{code:'VERSION_CONFLICT'}});
                    }
                    const editVersion = 'saved-'+saves.length;
                    servers[index] = {...servers[index],...policy,editVersion};
                    return route.fulfill({json:{success:true,editVersion}});
                }
                return route.fulfill({body:html,contentType:'text/html; charset=utf-8'});
            });
            await page.goto('http://configui.test/');
            const loaded = await page.evaluate(async value => {
                document.documentElement.dataset.theme = value;
                installEnvironmentGuards();
                switchPage('mcp-auth');
                await loadMcpAuth();
                return {count:mcpAuthRuntime.servers.length, error:mcpAuthRuntime.loadError};
            }, theme);
            assert.equal(loaded.count, 4, [loaded.error, ...errors, ...failedRequests].join('\n'));

            const choose = page.getByRole('button', {name:'选择工具'});
            const dialog = page.getByRole('dialog', {name:'需要鉴权的工具'});
            const search = dialog.getByRole('searchbox');
            const filter = dialog.getByRole('combobox');
            const list = dialog.getByRole('group', {name:'工具列表'});
            await choose.first().waitFor();
            assert.equal(await page.locator('#mcpAuthList').getByRole('button', {name:'保存',exact:true}).count(), 0);
            assert.equal(await page.locator('#mcpAuthList .mcp-auth-tool').count(), 0);
            assert.equal(await choose.nth(2).isDisabled(), true);
            await choose.nth(1).click();
            assert.equal(await page.locator('#mcpToolTitle').evaluate(el => el === document.activeElement), true);
            await page.keyboard.press('Tab');
            assert.equal(await search.evaluate(el => el === document.activeElement), true);
            assert.equal(await list.getByRole('checkbox', {name:'legacy_tool'}).isChecked(), true);
            await page.keyboard.press('Escape');
            assert.equal(await dialog.isVisible(), false);

            await choose.first().click();
            assert.equal(await list.getByRole('checkbox').count(), 120);
            assert.equal(await list.evaluate(el => el.scrollHeight > el.clientHeight), true);
            const box = await dialog.boundingBox();
            assert.ok(box.x >= 0 && box.x + box.width <= width && box.y >= 0 && box.y + box.height <= height);
            await search.fill('nomatch');
            assert.equal(await list.textContent(), '没有匹配的工具');
            assert.equal(await dialog.getByRole('checkbox', {name:'全选结果'}).isDisabled(), true);
            await search.fill('tool_11');
            await dialog.getByRole('checkbox', {name:'全选结果'}).check();
            await search.fill('');
            await filter.selectOption('selected');
            assert.equal(await list.getByRole('checkbox').count(), 11);
            await list.getByRole('checkbox', {name:'tool_110'}).click();
            assert.equal(await list.getByRole('checkbox').count(), 10);
            await dialog.getByRole('button', {name:'取消'}).click();
            assert.equal(await page.locator('#mcpAuthToolCount_0').textContent(), '已选 1 / 120');
            assert.deepEqual(saves, []);

            await choose.first().click();
            await filter.selectOption('selected');
            await list.getByRole('checkbox', {name:'tool_000'}).click();
            await dialog.getByRole('button', {name:'确定'}).click();
            assert.equal(await dialog.getByRole('status').last().textContent(), '请至少选择一个工具');
            await page.keyboard.press('Escape');
            assert.deepEqual(saves, []);

            const offCard = page.locator('#mcpAuthCard_3');
            const offToggle = offCard.getByRole('checkbox', {name:'启用白名单'});
            const offSlider = offCard.locator('.slider');
            await offSlider.click();
            assert.equal(await search.evaluate(el => el === document.activeElement), false);
            await dialog.getByRole('button', {name:'取消'}).click();
            assert.equal(await offToggle.isChecked(), false);
            assert.deepEqual(saves, []);
            await offSlider.click();
            await list.getByRole('checkbox', {name:'first_tool'}).check();
            await dialog.getByRole('button', {name:'确定'}).click();
            await page.waitForFunction(() => mcpAuthRuntime.servers[3].editVersion === 'saved-1');
            assert.deepEqual(saves[0], {
                serverId:'off',authEnabled:true,requiredToolNames:['first_tool'],allowedPrincipalIds:[],expectedVersion:'off'
            });

            const userSearch = offCard.getByRole('searchbox');
            const candidates = offCard.locator('.mcp-auth-candidates');
            const outside = offCard.getByRole('heading', {name:'off'});
            await userSearch.fill('企微用户');
            assert.equal(await candidates.isVisible(), true);
            if (width < 520) await outside.tap();
            else await outside.click();
            assert.equal(await candidates.isVisible(), false);
            assert.equal(await userSearch.getAttribute('aria-expanded'), 'false');
            assert.equal(await userSearch.inputValue(), '企微用户');
            await userSearch.click();
            assert.equal(await candidates.isVisible(), true);
            await userSearch.press('ArrowDown');
            assert.equal(await candidates.getByRole('button').evaluate(el => el === document.activeElement), true);
            await offCard.getByRole('button', {name:/企微用户/}).click();
            await page.waitForFunction(() => mcpAuthRuntime.servers[3].editVersion === 'saved-2');
            assert.equal(await candidates.isVisible(), false);
            assert.deepEqual(saves[1].allowedPrincipalIds, ['known']);

            let releaseSave;
            saveGate = new Promise(resolve => { releaseSave = resolve; });
            failNextSave = true;
            await userSearch.fill('manual');
            await userSearch.press('Enter');
            await offCard.getByText('保存中…', {exact:true}).waitFor();
            assert.equal(await offToggle.isDisabled(), true);
            assert.equal(await page.locator('#envTrigger').isDisabled(), true);
            releaseSave();
            saveGate = null;
            await offCard.getByRole('button', {name:'重试'}).click();
            await page.waitForFunction(() => mcpAuthRuntime.servers[3].editVersion === 'saved-4');
            assert.deepEqual(saves[2], saves[3]);
            assert.deepEqual(saves[3].allowedPrincipalIds, ['known','manual']);
            await offCard.getByRole('button', {name:'移除 manual'}).click();
            await page.waitForFunction(() => mcpAuthRuntime.servers[3].editVersion === 'saved-5');
            assert.deepEqual(saves[4].allowedPrincipalIds, ['known']);
            await offSlider.click();
            await page.waitForFunction(() => mcpAuthRuntime.servers[3].editVersion === 'saved-6');
            assert.equal(saves[5].authEnabled, false);
            assert.equal(saves[5].expectedVersion, 'saved-5');

            await choose.first().click();
            await search.fill('TOOL_119');
            await list.getByRole('checkbox', {name:'tool_119'}).check();
            // A refresh can replace or reorder cards while the picker is open.
            servers = [servers[1], {...servers[0], editVersion:'refreshed'}, ...servers.slice(2)];
            await page.evaluate(() => loadMcpAuth());
            await dialog.getByRole('button', {name:'确定'}).click();
            await page.getByRole('button', {name:'保留当前编辑'}).click();
            assert.equal(await page.locator('#mcpAuthToolCount_1').textContent(), '已选 2 / 120');
            assert.deepEqual(saves[6], {
                serverId:'many', authEnabled:true, requiredToolNames:['tool_000','tool_119'],
                allowedPrincipalIds:[], expectedVersion:'original'
            });
            assert.equal(saves.length, 7);
            assert.equal(servers[1].editVersion, 'refreshed');
            assert.deepEqual(errors, []);
            await page.close();
        }
        console.log('MCP tool picker passed at desktop and mobile widths');
    } finally {
        await browser.close();
    }
})().catch(error => {
    console.error(error);
    process.exitCode = 1;
});

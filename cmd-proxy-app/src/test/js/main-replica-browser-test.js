const assert = require('node:assert/strict');
const fs = require('node:fs');
const http = require('node:http');
const path = require('node:path');
const {chromium} = require('playwright');

const root = path.resolve(__dirname, '../../main/resources/configui');
const html = fs.readFileSync(path.join(root, 'index.html'), 'utf8')
    .replace(/<script[^>]*src="https?:[^>]*><\/script>/g, '')
    .replace(/<link[^>]*href="https?:[^>]*>/g, '')
    .replace('<script src="/assets/js/app.js"></script>', '');
const server = http.createServer((request, response) => {
    response.setHeader('Content-Type', request.url.endsWith('.css') ? 'text/css'
        : request.url.endsWith('.js') ? 'application/javascript' : 'text/html');
    response.end(request.url.startsWith('/assets/') ? fs.readFileSync(path.join(root, request.url)) : html);
});

(async () => {
    await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
    const browser = await chromium.launch({executablePath: process.env.CHROME_BIN || '/usr/bin/google-chrome',
        headless: true, args: ['--no-sandbox']});
    try {
        for (const width of [393, 1440]) {
            for (const theme of ['light', 'dark']) {
                const page = await browser.newPage({viewport: {width, height: 873}});
                const errors = [];
                page.on('pageerror', error => errors.push(error.message));
                await page.goto('http://127.0.0.1:' + server.address().port + '/');
                await page.evaluate(({width, theme}) => {
                    document.documentElement.dataset.theme = theme;
                    config.robots = [{name: 'Code Cmd Dev'}, {name: 'Hidden', onlySubAgent: true}];
                    starSessions.items = [
                        {groupId: 'replica10', state: 'READY', robotName: 'Code Cmd Dev', replicaNumber: 10},
                        {groupId: 'manual', state: 'BUSY', robotName: 'Code Cmd Dev',
                            title: '旧标题', latestInput: '修复构建脚本', replicaNumber: 1, source: 'manual'},
                        {groupId: 'wecom', state: 'READY', robotName: 'Very Long Agent Name '.repeat(4),
                            title: 'opaque-chat-id', latestInput: '请查看审批进度'.repeat(10), replicaNumber: 12, source: 'wecom'},
                        {groupId: 'primary', state: 'READY', robotName: 'Code Cmd Dev', title: '日常开发'}
                    ];
                    channelBindingTargets.sessions = starSessions.items.map(item => ({...item, active: true}));
                    channelBindingTargets.agents = [
                        {groupId: 'primary', robotName: 'Code Cmd Dev'},
                        {groupId: 'never-opened', robotName: '无会话智能体'}
                    ];
                    if (width < 860) document.querySelector('#page-sessions .session-sidebar').classList.add('open');
                    renderStarweaveSessions();
                    starSessions.selectedGroupId = 'manual';
                    renderStarweaveSessionDetail(false);
                }, {width, theme});
                assert.deepEqual(await page.locator('#starSessionHead .session-actions button')
                    .evaluateAll(buttons => buttons.map(button => button.title)),
                ['恢复会话', '会话文件', '重开当前会话', '取消当前执行', '删除会话']);
                const rows = page.locator('#starSessionList .main-conversation-item');
                assert.equal(await rows.count(), 4);
                assert.equal(await rows.nth(2).locator('.session-replica-number').textContent(), '10');
                assert.equal(await rows.nth(0).locator('.session-origin').count(), 0);
                assert.equal(await rows.nth(0).locator('.session-replica-number').count(), 0);
                assert.equal(await rows.nth(0).locator('.session-conversation-title').textContent(), '暂无消息');
                assert.equal(await rows.nth(1).locator('.session-replica-number').textContent(), '1');
                assert.equal(await rows.nth(1).locator('.session-origin').count(), 0);
                assert.equal(await rows.nth(1).locator('.session-conversation-title').textContent(), '修复构建脚本');
                assert.equal(await rows.nth(1).locator('.session-item-meta > span').first().textContent(), '最新会话');
                assert.equal(await rows.nth(3).locator('.session-origin').textContent(), '企微');
                assert.equal(await rows.nth(3).locator('.session-conversation-title').textContent(), '请查看审批进度'.repeat(10));
                const clips = await rows.nth(3).evaluate(row => {
                    const label = row.querySelector('.session-item-name');
                    const badge = row.querySelector('.session-replica-number');
                    const source = row.querySelector('.session-origin');
                    return label.scrollWidth > label.clientWidth
                        && badge.getBoundingClientRect().right <= source.getBoundingClientRect().left
                        && source.getBoundingClientRect().right <= row.getBoundingClientRect().right;
                });
                assert.ok(clips, width + ' / ' + theme);
                const sorted = await page.evaluate(() => {
                    starSessions.items.find(item => item.groupId === 'manual').lastActivityAt = 100;
                    starSessions.items.find(item => item.groupId === 'wecom').lastActivityAt = 200;
                    starSessions.items.find(item => item.groupId === 'primary').lastActivityAt = 10;
                    renderStarweaveSessions();
                    return sortedStarweaveSessions().map(item => item.groupId);
                });
                assert.deepEqual(sorted, ['wecom', 'manual', 'primary', 'replica10']);
                assert.equal(await rows.first().locator('.session-origin').textContent(), '企微');
                assert.equal(await rows.nth(1).locator('.session-replica-number').textContent(), '1');
                const activityOrder = await page.evaluate(() => {
                    const order = () => sortedStarweaveSessions().map(item => item.groupId);
                    starSessions.items.find(item => item.groupId === 'replica10').lastActivityAt = 250;
                    const afterReplica10 = order();
                    starSessions.items.find(item => item.groupId === 'manual').lastActivityAt = 300;
                    const afterReplica1 = order();
                    starSessions.items.find(item => item.groupId === 'wecom').lastActivityAt = 350;
                    return [afterReplica10, afterReplica1, order()];
                });
                assert.deepEqual(activityOrder, [
                    ['replica10', 'primary', 'manual', 'wecom'],
                    ['manual', 'primary', 'replica10', 'wecom'],
                    ['wecom', 'manual', 'primary', 'replica10']
                ]);
                await page.getByRole('button', {name: '新建会话', exact: true}).click();
                assert.deepEqual(await page.locator('#starReplicaAgent option').allTextContents(), ['Code Cmd Dev']);
                await page.evaluate(() => {
                    window.starPost = async (action, body) => {
                        window.replicaPost = {action, body};
                        return {groupId: 'new-replica'};
                    };
                    window.loadStarweaveSessions = async () => {};
                    window.selectStarweaveSession = async id => { window.openedReplica = id; };
                });
                await page.getByRole('button', {name: '创建', exact: true}).click();
                await page.waitForFunction(() => window.openedReplica === 'new-replica');
                assert.equal(await page.evaluate(() => replicaPost.action), 'replica');
                assert.equal(await page.evaluate(() => replicaPost.body.robotName), 'Code Cmd Dev');
                await page.evaluate(() => {
                    channelDialogDraft = newChannelDraft();
                    channelDialogDraft.binding.groupId = 'never-opened';
                    renderChannelDialogBody();
                    showDialog('channelDialog');
                });
                assert.equal(await page.locator('#channelDialog option:checked', {hasText: '无会话智能体'}).count(), 1);
                const toggle = page.getByRole('checkbox', {name: '按企微会话创建独立副本'});
                assert.equal(await toggle.isChecked(), true);
                await page.locator('.channel-replica-toggle .slider').click();
                assert.equal(await page.evaluate(() => channelDialogDraft.binding.createConversationReplica), false);
                assert.deepEqual(errors, []);
                console.log('PASS Main replica rows, creation and WeCom toggle: ' + width + 'px / ' + theme);
                await page.close();
            }
        }
    } finally {
        await browser.close();
        server.close();
    }
})().catch(error => { console.error(error); server.close(); process.exitCode = 1; });

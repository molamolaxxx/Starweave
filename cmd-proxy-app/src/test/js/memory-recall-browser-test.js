const assert = require('node:assert/strict');
const fs = require('node:fs');
const http = require('node:http');
const path = require('node:path');
const {chromium} = require('playwright');

const root = path.resolve(__dirname, '../../main/resources/configui');
const markup = fs.readFileSync(path.join(root, 'index.html'), 'utf8')
    .replace('<script src="/assets/js/app.js"></script>', '');
const server = http.createServer((req, res) => {
    if (req.url === '/') {
        res.setHeader('Content-Type', 'text/html');
        res.end(markup);
        return;
    }
    const file = path.join(root, new URL(req.url, 'http://localhost').pathname);
    if (!fs.existsSync(file) || !fs.statSync(file).isFile()) {
        res.writeHead(404).end();
        return;
    }
    if (file.endsWith('.css')) res.setHeader('Content-Type', 'text/css');
    if (file.endsWith('.js')) res.setHeader('Content-Type', 'application/javascript');
    res.end(fs.readFileSync(file));
});

async function run() {
    await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
    const browser = await chromium.launch({
        executablePath: process.env.CHROME_BIN || '/usr/bin/google-chrome',
        args: ['--no-sandbox']
    });
    try {
        for (const [width, height] of [[320, 640], [390, 844], [1440, 900]]) {
            for (const theme of ['light', 'dark']) {
                const page = await browser.newPage({viewport: {width, height}});
                const errors = [];
                page.on('pageerror', error => errors.push(error.message));
                await page.route('https://**/*', route => route.abort());
                await page.goto('http://127.0.0.1:' + server.address().port + '/');
                await page.evaluate(async theme => {
                    document.documentElement.dataset.theme = theme;
                    config.robots = [{name:'Agent A', agentProvider:'REMOTE_STARCORE_ACP'}];
                    api = async (url, options) => {
                        if(url === '/api/memory-embedding/index'){
                            if(options.body)throw new Error('Unexpected index request body');
                            const pending=options.method==='POST'?2:0;
                            return {ok:true,json:async () => ({ok:true,scopes:2,pending,completed:2-pending,retrying:0,cancelled:0})};
                        }
                        if (url === '/api/memory-embedding/test') {
                            const request = JSON.parse(options.body);
                            if (request.dimensions !== 256 || request.model !== 'browser-model') {
                                throw new Error('Unexpected embedding configuration');
                            }
                            return {ok:true,json:async () => ({ok:true,dimensions:256})};
                        }
                        if (!url.startsWith('/api/agent-resources/memory-recall')) {
                            return {ok:true,json:async () => ({ok:true,nodes:[]})};
                        }
                        if (!url.endsWith('?robot=Agent%20A') || options.method !== 'POST') {
                            throw new Error('Unexpected recall request');
                        }
                        const {question} = JSON.parse(options.body);
                        if(question === '等待') await new Promise(resolve => {window.finishRecall = resolve});
                        if(question === '失败') return {ok:false,json:async () => ({message:'索引读取失败'})};
                        const results = question === '为空' ? [] : [
                            {title:'固定偏好',type:'feedback',pinned:true},
                            {title:'<b>普通记忆</b>',type:'project',summary:'长文本'.repeat(200),vectorHit:true,similarity:.8123}
                        ];
                        return {ok:true,json:async () => ({
                            ok:true,limit:3,results,vectorStatus:question==='更新中'?'partial':'ready',
                            vectorPercent:50,indexed:1,total:2,
                            textResults:[{title:'文本对照',type:'project'}]
                        })};
                    };
                    document.getElementById('page-basic').classList.add('active');
                    renderMemoryEmbedding();
                }, theme);
                const ratio=page.locator('#cfgMemoryVectorPercent');
                assert.equal(await ratio.isDisabled(), true);
                assert.equal(await ratio.inputValue(), '0');
                await page.locator('.memory-embedding-model summary').click();
                await page.locator('#cfgEmbeddingUrl').fill('https://example.com/v1');
                await page.locator('#cfgEmbeddingKey').fill('test-key');
                await page.locator('#cfgEmbeddingModel').fill('browser-model');
                await page.locator('#cfgEmbeddingDimensions').fill('256');
                assert.equal(await ratio.isEnabled(), true);
                assert.equal(await ratio.inputValue(), '50');
                await page.locator('#cfgEmbeddingTest').click();
                await page.getByText('连接成功 · 256 维', {exact:true}).waitFor();
                const refresh=page.locator('#cfgEmbeddingIndex');
                assert.equal(await refresh.isDisabled(), true);
                assert.equal(await page.locator('.memory-embedding-ratio label').evaluate(el =>
                    getComputedStyle(el).fontWeight), '400');
                assert.equal(await page.locator('.memory-embedding-model summary').evaluate(el =>
                    getComputedStyle(el).fontWeight), '400');
                await page.evaluate(() => {
                    config.memoryEmbedding=Object.assign({},config.memoryEmbedding,{apiKey:'********'});
                    renderMemoryEmbedding();
                });
                await refresh.click();
                await page.getByText('正在更新向量索引 · 0 / 2 个记忆库已处理',{exact:true}).waitFor();
                assert.equal(await refresh.getAttribute('aria-busy'),'true');
                assert.equal(await page.locator('#cfgEmbeddingIndexSpinner').isVisible(),true);
                await page.getByText('向量索引更新完成 · 2 个记忆库',{exact:true}).waitFor();
                assert.equal(await refresh.getAttribute('aria-busy'),'false');
                assert.equal(await refresh.isEnabled(),true);
                await ratio.fill('0');
                assert.equal(await page.evaluate(() => config.memoryEmbedding.vectorPercent), 0);
                assert.equal(await page.locator('#memoryEmbeddingSettings').evaluate(el =>
                    el.scrollWidth <= el.clientWidth), true);
                await page.evaluate(async () => {
                    await openAgentResource(0, 'skill');
                    window.hiddenOnSkill = document.getElementById('resourceRecallButton').hidden;
                    await openAgentResource(0, 'memory');
                });
                assert.equal(await page.evaluate(() => window.hiddenOnSkill), true);
                await page.locator('#resourceRecallButton').click();
                const question = page.locator('#memoryRecallQuestion');
                const status = page.locator('#memoryRecallStatus');
                const results = page.locator('#memoryRecallList');
                assert.equal(await question.evaluate(el => el === document.activeElement), true);
                for (const [input, output] of [['失败','索引读取失败'],['为空','暂无可召回的记忆'],['移动端','普通 1 / 3 · 固定 1']]) {
                    await question.fill(input);
                    await page.locator('#memoryRecallSubmit').click();
                    await status.getByText(output, {exact:true}).waitFor();
                }
                assert.equal(await results.locator('li').count(), 2);
                assert.equal(await results.locator('b').count(), 0);
                assert.equal(await results.locator('strong').last().textContent(), '<b>普通记忆</b>');
                await results.getByText('相似度 0.812', {exact:true}).waitFor();
                await page.locator('#memoryRecallMode').selectOption('text');
                await results.getByText('文本对照', {exact:true}).waitFor();
                await page.locator('#memoryRecallMode').selectOption('hybrid');
                await question.fill('更新中');
                await page.locator('#memoryRecallSubmit').click();
                await page.getByText('向量索引更新中 1 / 2', {exact:true}).waitFor();
                await results.getByText('相似度 0.812', {exact:true}).waitFor();
                assert.equal(await page.locator('.memory-recall-dialog').evaluate(el => {
                    const bounds = el.getBoundingClientRect();
                    const body = el.querySelector('.memory-recall-body');
                    return bounds.left >= 0 && bounds.right <= innerWidth && bounds.top >= 0
                        && bounds.bottom <= innerHeight && body.scrollWidth <= body.clientWidth;
                }), true);
                await question.fill('等待');
                await page.locator('#memoryRecallSubmit').click();
                await page.waitForFunction(() => Boolean(window.finishRecall));
                assert.equal(await page.locator('#memoryRecallSubmit').isDisabled(), true);
                await question.press('Escape');
                assert.equal(await page.locator('#resourceRecallButton').evaluate(el => el === document.activeElement), true);
                await page.locator('#resourceRecallButton').click();
                await page.evaluate(() => window.finishRecall());
                assert.equal(await results.locator('li').count(), 0);
                assert.deepEqual(errors, []);
                await page.close();
            }
        }
        console.log('Memory recall dialog passed at 320px, 390px and 1440px in both themes.');
    } finally {
        await browser.close();
        server.close();
    }
}
run().catch(error => {
    console.error(error);
    server.close();
    process.exitCode = 1;
});

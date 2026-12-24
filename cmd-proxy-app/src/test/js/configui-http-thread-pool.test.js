const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const root = path.resolve(__dirname, '../../main/resources/configui');
const source = fs.readFileSync(path.join(root, 'assets/js/agents.js'), 'utf8');
const save = source.slice(source.indexOf('async function saveConfig('), source.indexOf('async function refreshService('));
function fixture(value) {
    let saved;
    const context = vm.createContext({
        config: {configUi: {enabled: true, port: 10528, extra: 'preserved'}},
        configSavePending: false,
        configEditRevision: 0,
        document: {getElementById: id => ({
            cfgHttpThreadPoolSize: {value}, cfgEnabled: {checked: true},
            cfgPort: {value: '10528'}, cfgTalkToBusyMode: {value: 'QUEUE'}
        }[id])},
        api: async (url, options) => {saved = JSON.parse(options.body); return {json: async () => ({ok: true})};},
        clearDirty() {}, showSnackbar() {}, currentPort: () => 10528
    });
    vm.runInContext(save, context);
    return {context, saved: () => saved};
}
test('saves an adjustable HTTP thread count without dropping other ConfigUI options', async () => {
    const f = fixture('128');
    assert.equal(await f.context.saveConfig(true), true);
    assert.deepEqual(f.saved().configUi, {enabled: true, port: 10528, extra: 'preserved', httpThreadPoolSize: 128});
});
test('saves Embedding dimensions and masks the key in the form after success', async () => {
    const f = fixture('32');
    f.context.config.memoryEmbedding = {
        url: 'https://example.com/v1', model: 'test-model',
        apiKey: 'test-key', dimensions: 256, vectorPercent: 0
    };
    assert.equal(await f.context.saveConfig(true), true);
    assert.equal(f.saved().memoryEmbedding.dimensions, 256);
    assert.equal(f.saved().memoryEmbedding.vectorPercent, 0);
    assert.equal(f.saved().memoryEmbedding.apiKey, 'test-key');
    assert.equal(f.context.config.memoryEmbedding.apiKey, '********');
});
test('rejects invalid input before sending a configuration mutation', async () => {
    for (const value of ['', '0', '-1', '1.5', '1025', 'abc']) {
        const f = fixture(value);
        assert.equal(await f.context.saveConfig(true), false, value);
        assert.equal(f.saved(), undefined);
    }
});

test('update directory renders, persists with the config version, and resets to Gitee', async () => {
    const f = fixture('32');
    const ctx = f.context;
    const html = fs.readFileSync(path.join(root, 'index.html'), 'utf8');
    const input = {placeholder: html.match(/id="cfgAppUpdateUrl" placeholder="([^"]+)"/)[1]};
    const original = ctx.document.getElementById;
    ctx.document.getElementById = id => id === 'cfgAppUpdateUrl' ? input : original(id) || {value: ""};
    Object.assign(ctx.config, {_configVersion: 'v1', robots: [], channels: [], externalTaskApis: [], agentGateways: []});
    for (const name of ['isAllConfiguredProxiesEnabled','renderProviderOptions','renderChatters','renderChannels',
        'renderExternalTaskApis','renderAgentGateways','renderRobots']) ctx[name] = () => {};
    const core = fs.readFileSync(path.join(root, 'assets/js/core.js'), 'utf8');
    vm.runInContext(core.slice(core.indexOf('function renderConfig()')), ctx);
    ctx.renderConfig();
    assert.equal(input.value, 'https://gitee.com/molamolaxxx/cmd-proxy-releases/releases/download/latest');
    input.value = ' http://106.54.193.10/download ';
    assert.equal(await ctx.saveConfig(true), true);
    assert.equal(f.saved()._configVersion, 'v1');
    assert.equal(f.saved().appUpdateUrl, 'http://106.54.193.10/download');
    input.value = '';
    ctx.renderConfig();
    assert.equal(input.value, f.saved().appUpdateUrl);
    input.value = ' ';
    assert.equal(await ctx.saveConfig(true), true);
    assert.equal(f.saved().appUpdateUrl, input.placeholder);
});

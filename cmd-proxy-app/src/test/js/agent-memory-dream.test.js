const test = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const vm = require('node:vm')

const html = fs.readFileSync(path.resolve(__dirname,
    '../../main/resources/configui/assets/js/resources.js'), 'utf8')
const start = html.indexOf('function updateAgentMemoryDreamButton()')
const end = html.indexOf('async function reloadAgentResource()', start)
assert.ok(start >= 0 && end > start)

function fixture() {
    const button = {style: {}, disabled: true, title: ''}
    const label = {textContent: ''}
    const health = {}
    const notices = []
    let reloads = 0
    const context = vm.createContext({
        document: {getElementById: id => id === 'resourceDreamButton' ? button : id === 'resourceMemoryHealth' ? health : label},
        resourceState: {kind: 'memory'},
        resourceDream: {robot: 'Agent A', available: false, running: false,
            pending: true, pendingText: '正在检查…', timer: null},
        showSnackbar: message => notices.push(message),
        reloadAgentResource: () => { reloads++ },
        setTimeout: () => 1,
        clearTimeout: () => {}
    })
    vm.runInContext(html.slice(start, end), context)
    return {context, button, label, health, notices, get reloads() { return reloads }}
}

test('memory dream stays disabled throughout background work and refreshes on completion', async () => {
    const view = fixture()
    let resolvePost
    let status = {ok: true, available: true, running: false}
    let posts = 0
    view.context.api = (url, options) => {
        if (options && options.method === 'POST') {
            posts++
            return new Promise(resolve => { resolvePost = resolve })
        }
        return Promise.resolve({ok: true, json: async () => status})
    }
    await view.context.checkAgentMemoryDream()
    assert.equal(view.button.disabled, false)
    const first = view.context.triggerAgentMemoryDream()
    await view.context.triggerAgentMemoryDream()
    assert.equal(posts, 1)
    assert.equal(view.button.disabled, true)
    assert.equal(view.label.textContent, '正在触发整理…')
    resolvePost({ok: true, json: async () => ({ok: true, running: true})})
    await first
    assert.equal(view.label.textContent, '记忆整理中…')
    assert.equal(view.button.disabled, true)
    await view.context.triggerAgentMemoryDream()
    assert.equal(posts, 1)
    status = {ok: true, available: true, running: false}
    await view.context.checkAgentMemoryDream()
    assert.equal(view.button.disabled, false)
    assert.equal(view.reloads, 1)
})

test('opening memory viewer during an existing dream shows the running label', async () => {
    const view = fixture()
    view.context.api = async () => ({ok: true, json: async () =>
        ({ok: true, available: true, running: true})})
    await view.context.checkAgentMemoryDream()
    assert.equal(view.label.textContent, '记忆整理中…')
    assert.equal(view.button.disabled, true)
})

test('memory panel cleans legacy capacity and keeps custom directory and recall settings', () => {
    const js = fs.readFileSync(path.resolve(__dirname, '../../main/resources/configui/assets/js/agents.js'),'utf8')
    const m = {maxEntriesPerProject:30, projectExpireDays:30, baseDir:'custom', dynamicRecallEnabled:false}
    const context = vm.createContext({m,orig:{memory:m},robot:{},continuation:{},esc:x=>x,memoryRobotOptions:()=>''})
    vm.runInContext(js.slice(js.indexOf('var memoryTab='),js.indexOf('var relationsTab=')),context)
    const fields={}
    for (const el of context.memoryTab.matchAll(/<(input|select) [^>]*id="(dMem\w+)"[^>]*>/g))
        fields[el[2]]={value:(el[0].match(/value="([^"]*)"/)||[])[1]||'',checked:el[0].includes(' checked')}
    context.document={getElementById:id=>fields[id]}
    vm.runInContext('(function(){'+js.slice(js.indexOf('var memReadEnabled='),js.indexOf('robot.subAgents=dlgSubAgents'))+'})()',context)
    assert.equal(context.robot.memory.capacity,2000)
    assert.equal(context.robot.memory.maxEntriesPerProject,undefined)
    assert.equal(context.robot.memory.projectExpireDays,undefined)
    assert.equal(context.robot.memory.baseDir,'custom')
    assert.equal(context.robot.memory.recallLimit,20)
    assert.equal(context.robot.memory.recallTokenBudget,2000)
    assert.equal(context.robot.memory.dynamicRecallEnabled,false)
})

test('memory health displays one total, pins and missing details', async () => {
    const view = fixture()
    view.context.api = async () => ({ok:true, json:async () => ({ok:true,health:{total:31,pinned:2,missing:1}})})
    await view.context.checkAgentMemoryDream()
    assert.equal(view.health.hidden,false)
    assert.equal(view.health.textContent,'共 31 条 · 固定 2 · 缺失 1')
})

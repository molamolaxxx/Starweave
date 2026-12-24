const test = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const vm = require('node:vm')

const root = path.resolve(__dirname, '../../main/resources/configui')
const resources = fs.readFileSync(path.join(root, 'assets/js/resources.js'), 'utf8')
const starweave = fs.readFileSync(path.join(root, 'assets/js/starweave.js'), 'utf8')
const esc = value => String(value).replace(/&/g, '&amp;').replace(/</g, '&lt;')
    .replace(/>/g, '&gt;').replace(/"/g, '&quot;').replace(/'/g, '&#39;')
const context = vm.createContext({esc})
vm.runInContext(fs.readFileSync(path.join(root, 'assets/js/highlight.min.js'), 'utf8'), context)
vm.runInContext(resources, context)
const languages = starweave.slice(starweave.indexOf('function fileLinkLanguage('),
    starweave.indexOf('function showFileLinkLoading('))
vm.runInContext(languages, context)
const metadata = '---\nid: memory_one\ntitle: 环境\nsession_ref: ["' + 'a'.repeat(160) + '"]\n---\n\n正文\n\n章节\n---\n内容'

test('file metadata stays separate while Markdown headings in the body still render', () => {
    const rendered = context.renderMarkdownDocument(metadata)
    assert.match(rendered, /class="markdown-metadata"/)
    assert.match(rendered, /session_ref/)
    assert.match(rendered, /<p>正文<\/p><h2>章节<\/h2>/)
    assert.doesNotMatch(rendered, /<h[1-6]>session_ref/)
    assert.equal(context.renderMarkdownDocument('标题\n---\n正文'), context.renderMarkdown('标题\n---\n正文'))
    assert.match(context.renderMarkdownDocument('\uFEFF' + metadata.replace(/\n/g, '\r\n')), /markdown-metadata/)
    assert.doesNotMatch(context.renderMarkdownDocument('---\ntitle: incomplete'), /markdown-metadata/)
})

test('source files receive language-specific highlighting with multiline state and safe escaping', () => {
    for (const [file, code] of [
        ['App.java', '/* first\nsecond */\npublic class App { String value = "<img src=x>"; }'],
        ['app.ts', 'const value: string = "hello";'],
        ['app.py', 'def run():\n    return "hello"'],
        ['app.kt', 'fun main() { val value = 42 }'],
        ['app.go', 'package main\nfunc main() {}'],
        ['app.rs', 'fn main() { let value = 42; }'],
        ['query.sql', "SELECT name FROM users WHERE id = 42;"],
        ['app.sh', 'echo "hello" # comment'],
        ['app.json', '{"value": true}'],
        ['app.yaml', 'value: true'],
        ['app.html', '<script>alert(1)</script>']
    ]) {
        const rendered = context.highlightResourceCode(code, context.fileLinkLanguage(file))
        assert.match(rendered, /class="hljs-/, file)
        assert.equal(rendered.split('\n').length, code.split('\n').length, file)
        assert.doesNotMatch(rendered, /<img|<script>/, file)
    }
    assert.equal(context.highlightResourceCode('<unsafe>', 'unknown'), '&lt;unsafe&gt;')
    assert.equal(context.highlightResourceCode('const value = 1', 'text'), 'const value = 1')
})

test('Markdown code fences and session resource previews use the same highlighter', () => {
    assert.match(context.renderMarkdown('```java\npublic class App {}\n```'), /hljs-keyword/)
    assert.match(context.renderResourceTextPreview('const value = 1', 'app.js'), /hljs-keyword/)
    assert.match(context.renderResourceTextPreview(metadata, 'memory.md'), /markdown-metadata/)
    assert.doesNotMatch(context.renderMarkdownDocument('---\ntitle: <img src=x onerror=alert(1)>\n---\n正文'), /<img/)
})

test('session file dialogs bound large text and render the preview as plain text', () => {
    const file = {fileName: 'notes.md', content: '<b>' + 'a'.repeat(128 * 1024) + 'END'}
    for (const formatted of [true, false]) {
        const rendered = context.renderSessionResourceText(file, formatted)
        assert.match(rendered, /^<pre class="resource-code">&lt;b&gt;/)
        assert.match(rendered, /预览已截断/)
        assert.doesNotMatch(rendered, /END|markdown-body/)
    }
    assert.match(context.renderSessionResourceText({fileName: 'notes.md', content: '# Title'}, true), /<h1>Title<\/h1>/)
})

test('mobile and desktop previews fit the viewport and keep code line positioning in both themes', async () => {
    const {chromium} = require('playwright')
    const browser = await chromium.launch({executablePath: process.env.CHROME_BIN || '/usr/bin/google-chrome',
        headless: true, args: ['--no-sandbox']})
    try {
        for (const width of [393, 1440]) for (const theme of ['light', 'dark']) {
            const page = await browser.newPage({viewport: {width, height: 873}})
            const markup = fs.readFileSync(path.join(root, 'index.html'), 'utf8')
                .replace(/<script\b[^>]*>[\s\S]*?<\/script>/g, '')
                .replace(/<link\b[^>]*>/g, '')
            await page.setContent(markup)
            for (const css of ['base', 'resources', 'starweave', 'responsive', 'dark-theme'])
                await page.addStyleTag({path: path.join(root, 'assets/css', css + '.css')})
            await page.addScriptTag({path: path.join(root, 'assets/js/highlight.min.js')})
            await page.addScriptTag({content: 'var esc=' + esc.toString() + ';' + resources + languages})
            await page.evaluate(({theme, metadata}) => {
                document.documentElement.dataset.theme = theme
                document.getElementById('resourceDialog').classList.add('show')
                renderAgentResourceContent({fileName: 'memory.md', renderMode: 'markdown', content: metadata})
            }, {theme, metadata})
            const layout = await page.locator('#resourceViewer').evaluate(el => ({
                width: el.clientWidth, scroll: el.scrollWidth,
                metadata: el.querySelector('.markdown-metadata').getBoundingClientRect().width,
                h2: el.querySelector('h2').textContent
            }))
            assert.ok(layout.scroll <= layout.width + 1, JSON.stringify({width, theme, layout}))
            assert.equal(layout.h2, '章节')
            await page.evaluate(() => {
                document.getElementById('resourceDialog').classList.remove('show')
                document.getElementById('fileLinkPreviewDialog').classList.add('show')
            })
            await page.addScriptTag({content: starweave.slice(starweave.indexOf('function hideFileLinkSurfaces('),
                starweave.indexOf('async function openFileLinkPreview('))})
            await page.addScriptTag({content: starweave.slice(starweave.indexOf('function renderFileLinkPreview('),
                starweave.indexOf('function toggleFileLinkPreviewMode('))})
            await page.evaluate(metadata => {
                window.fileLinkPreview = {mode: 'PREVIEW', data: {fileName: 'memory.md', renderMode: 'MARKDOWN', content: metadata}}
                renderFileLinkPreview()
            }, metadata)
            assert.equal(await page.locator('#fileLinkPreviewMarkdown .markdown-metadata').count(), 1)
            assert.ok(await page.locator('#fileLinkPreviewMarkdown').evaluate(el => el.scrollWidth <= el.clientWidth + 1))
            await page.evaluate(() => renderFileLinkSource({fileName: 'App.java', lineCount: 3,
                content: '/* first\nsecond */\npublic class App {}', requestedLine: 3}))
            assert.equal(await page.locator('#fileLinkPreviewCode').textContent(), '/* first\nsecond */\npublic class App {}')
            assert.equal(await page.locator('#fileLinkPreviewGutter').textContent(), '1\n2\n3')
            assert.ok(await page.locator('#fileLinkPreviewCode .hljs-keyword').count())
            assert.equal(await page.locator('#fileLinkPreviewFocus').evaluate(el => el.style.top), width <= 520 ? '54px' : '56px')
            await page.close()
        }
    } finally { await browser.close() }
})

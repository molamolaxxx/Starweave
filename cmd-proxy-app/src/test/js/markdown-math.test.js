const test = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const vm = require('node:vm')
const assets = path.resolve(__dirname, '../../main/resources/configui/assets')
const katex = require(path.join(assets, 'vendor/katex/katex.min.js'))
const context = vm.createContext({katex, esc: value => String(value)
    .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;').replace(/'/g, '&#39;')})
vm.runInContext(fs.readFileSync(path.join(assets, 'js/resources.js'), 'utf8'), context)

test('renders both inline delimiters without losing TeX escapes or subscripts', () => {
    for (const source of [String.raw`公式 \(a_i + \frac{1}{2}\) 完成`, '$x$', '$a_i+b_i$']) {
        const html = context.renderMarkdown(source)
        assert.match(html, /class="katex"/)
        assert.match(html, /<math /)
        assert.doesNotMatch(html, /<em>|\u0000/)
    }
})

test('renders multiline display formulas with both delimiters and adjacent prose', () => {
    for (const [open, close] of [['$$', '$$'], ['\\[', '\\]']]) {
        const html = context.renderMarkdown('前文\n' + open + '\n' +
            String.raw`x = \frac{-b \pm \sqrt{b^2-4ac}}{2a}` + '\n' + close + '\n后文')
        assert.match(html, /<p>前文<\/p><div class="markdown-math-block">/)
        assert.match(html, /class="katex-display"/)
        assert.match(html, /<p>后文<\/p>$/)
    }
    assert.match(context.renderMarkdown('$$x^2$$'), /katex-display/)
})

test('keeps code, escaped dollar signs and prices literal', () => {
    for (const source of ['`$x$ \\(x\\)`', '```tex\n$$x$$\n```',
        '    $$x$$', String.raw`\$x\$`, '价格 $5 和 $10', 'USD $20.00']) {
        assert.doesNotMatch(context.renderMarkdown(source), /class="katex/)
    }
})

test('supports formulas in lists, quotes and tables', () => {
    for (const source of ['- $x_i$', '> \\(x^2\\)', '| 值 |\n| --- |\n| $x$ |']) {
        assert.match(context.renderMarkdown(source), /class="katex"/)
    }
})

test('incomplete streaming formulas stay readable and render when closed', () => {
    assert.doesNotMatch(context.renderMarkdown('$$\n\\frac{1}{2}'), /class="katex/)
    assert.match(context.renderMarkdown('$$\n\\frac{1}{2}\n$$'), /katex-display/)
    assert.equal(context.renderMarkdown('值 \\(x'), '<p>值 \\(x</p>')
    assert.match(context.renderMarkdown('值 \\(x\\)'), /class="katex"/)
})

test('invalid formulas and hostile input cannot inject HTML or trusted links', () => {
    const invalid = context.renderMarkdown('$$\\frac{<script>alert(1)</script>}$$')
    assert.doesNotMatch(invalid, /<script>/)
    assert.match(invalid, /math-source/)
    const hostile = context.renderMarkdown(String.raw`$\href{javascript:alert(1)}{x}$`)
    assert.doesNotMatch(hostile, /href="javascript:/)
    assert.doesNotMatch(context.renderMarkdown(String.raw`$\htmlClass{evil}{x}$`), /class="evil"/)
})

test('all CSS font URLs refer to bundled WOFF2 files registered by the server', () => {
    const css = fs.readFileSync(path.join(assets, 'vendor/katex/katex.min.css'), 'utf8')
    const server = fs.readFileSync(path.resolve(__dirname,
        '../../main/java/com/mola/cmd/proxy/app/acp/configui/ConfigUiServer.java'), 'utf8')
    const urls = [...css.matchAll(/url\(([^)]+)\)/g)].map(match => match[1])
    assert.ok(urls.length > 10)
    for (const url of urls) {
        assert.ok(url.endsWith('.woff2'), url)
        assert.ok(fs.existsSync(path.join(assets, 'vendor/katex', url)), url)
        assert.ok(server.includes('vendor/katex/' + url), url)
    }
})

test('does not reinterpret an incomplete display delimiter as inline math', () => {
    for (const source of ['$$x$', '$$x', '\\[x']) {
        const html = context.renderMarkdown(source)
        assert.doesNotMatch(html, /class="katex/)
        assert.ok(html.includes(source))
    }
    assert.ok(context.renderMarkdown('$$\n\\frac{1}{2}').includes('$$\n\\frac{1}{2}'))
})

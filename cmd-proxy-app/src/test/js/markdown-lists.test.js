const test = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const vm = require('node:vm')
const context = vm.createContext({esc: value => String(value).replace(/&/g, '&amp;')
    .replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;')})
vm.runInContext(fs.readFileSync(path.resolve(__dirname,
    '../../main/resources/configui/assets/js/resources.js'), 'utf8'), context)
const render = source => context.renderMarkdown(source)

test('screenshot structure keeps descriptions and code in one numbered list', () => {
    const source = '1. **宿主提供 MCP。**\n   说明一。\n\n2. **能力开关。**\n   ```text\n   浏览器操作 [开启]\n   ```\n   说明二。\n\n3. **仅允许宿主本机运行。**\n   说明三。\n\n4. **自动选择。**\n   说明四。\n\n5. **占用控制。**\n   说明五。\n\n6. **断线去重。**\n   说明六。'
    const html = render(source)
    assert.equal((html.match(/<ol(?:>| )/g) || []).length, 1)
    assert.equal((html.match(/<li>/g) || []).length, 6)
    assert.match(html, /<li><p><strong>能力开关。<\/strong><\/p><pre><code class="language-text">浏览器操作 \[开启\]<\/code><\/pre><p>说明二。<\/p><\/li>/)
    assert.match(html, /说明六。<\/p><\/li><\/ol>$/)
})

test('blank-separated entries remain one loose list', () => {
    assert.equal(render('1. 第一项\n\n2. 第二项'), '<ol><li><p>第一项</p></li><li><p>第二项</p></li></ol>')
})

test('preserves start numbers including zero and parenthesis markers', () => {
    assert.equal(render('3. 第三项\n4. 第四项'), '<ol start="3"><li>第三项</li><li>第四项</li></ol>')
    assert.equal(render('0) 零\n1) 一'), '<ol start="0"><li>零</li><li>一</li></ol>')
    assert.equal(render('1. 一\n1. 二'), '<ol><li>一</li><li>二</li></ol>')
})

test('nested lists stay inside their parent and preserve their own start', () => {
    assert.equal(render('1. 父项\n   - 子项\n     3. 孙项\n     4. 孙项二\n   - 子项二\n2. 父项二'),
        '<ol><li>父项<ul><li>子项<ol start="3"><li>孙项</li><li>孙项二</li></ol></li><li>子项二</li></ul></li><li>父项二</li></ol>')
})

test('paragraphs, quotes, and indented code belong to the current item', () => {
    const html = render('1. 标题\n\n   第二段。\n\n   > 引用\n\n       const n = 1;\n\n2. 下一项')
    assert.match(html, /第二段。<\/p><blockquote><p>引用<\/p><\/blockquote><pre><code>const n = 1;<\/code><\/pre><\/li><li>/)
})

test('outside paragraphs and headings end a list; later lists retain start', () => {
    assert.equal(render('1. 一\n\n外部段落\n\n4. 四'), '<ol><li>一</li></ol><p>外部段落</p><ol start="4"><li>四</li></ol>')
    assert.equal(render('1. 一\n## 标题\n3. 三'), '<ol><li>一</li></ol><h2>标题</h2><ol start="3"><li>三</li></ol>')
})

test('task lists, lazy paragraph continuations, and escaping still work', () => {
    assert.equal(render('- [x] 完成\n- [ ] 待办'), '<ul><li class="task-list-item"><input class="markdown-task" type="checkbox" disabled checked>完成</li><li class="task-list-item"><input class="markdown-task" type="checkbox" disabled>待办</li></ul>')
    assert.equal(render('1. 第一行\n继续说明\n2. <script>'), '<ol><li>第一行 继续说明</li><li>&lt;script&gt;</li></ol>')
})

test('list-looking text inside fenced code stays literal', () => {
    assert.equal(render('1. 示例\n   ```\n   1. literal\n\n   2. literal\n   ```\n2. 下一项').match(/<li>/g).length, 2)
    assert.match(render('1. 示例\n   ```\n   1. literal\n   ```'), /<pre><code>1\. literal<\/code><\/pre>/)
})

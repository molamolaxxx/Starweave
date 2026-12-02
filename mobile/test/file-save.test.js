'use strict';
const {test} = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const controls = fs.readFileSync(require('node:path').join(__dirname, '../www/page-controls.js'), 'utf8');

for (const platform of ['android', 'legacy-android', 'ios']) test(platform + ' save bridge preserves binary, handles cancel/failure, and rejects overlap', async () => {
  const messages = [];
  class Reader {
    readAsDataURL(blob) { blob.arrayBuffer().then(bytes => { this.result = 'data:application/octet-stream;base64,' + Buffer.from(bytes).toString('base64');this.onload(); }); }
  }
  const bridge = {postMessage(value) { messages.push(JSON.parse(value)); }};
  const bridges = {
    android: {starweaveNative: bridge},
    'legacy-android': {cordova_iab: bridge},
    ios: {webkit: {messageHandlers: {cordova_iab: bridge}}}
  };
  const window = {location: {href: 'https://center.example/', origin: 'https://center.example'}, ...bridges[platform]};
  const context = vm.createContext({window, FileReader: Reader, URL, Promise, document: {
    addEventListener() {}, getElementById() { return null; }, querySelector() { return null; },
    createElement() { return {textContent: '', style: {}}; }, head: {appendChild() {}}
  }, MutationObserver: class {observe() {}}, setTimeout, clearTimeout});
  // Only install download and navigation bridges; the management UI is independent.
  const source = controls.slice(0, controls.indexOf('  var section =')) + '\n}';
  vm.runInContext(source, context);context.starweaveInstallPageControls('https://center.example/');
  const bytes = Buffer.from([80, 75, 0, 255, 10]);
  const save = window.starweaveSaveFile(new Blob([bytes]), '测试.jar');
  await assert.rejects(window.starweaveSaveFile(new Blob([]), 'other'), /已有文件/);
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(messages[0].type, 'starweave-save-file');
  assert.equal(messages[0].fileName, '测试.jar');
  assert.deepEqual(Buffer.from(messages[0].contentBase64, 'base64'), bytes);
  window.starweaveCompleteSave('stale-id', null, {});
  window.starweaveCompleteSave(messages[0].id, null, {cancelled: true});
  assert.equal((await save).cancelled, true);
  const failure = window.starweaveSaveFile(new Blob([]), 'empty');
  await new Promise(resolve => setImmediate(resolve));
  window.starweaveCompleteSave(messages.at(-1).id, '写入失败');
  await assert.rejects(failure, /写入失败/);
  await assert.rejects(window.starweaveSaveFile({size: 20 * 1024 * 1024 + 1}, 'large'), /20 MiB/);
});

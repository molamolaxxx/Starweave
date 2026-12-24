// Compatibility patch for @agentclientprotocol/codex-acp 2.14.0.
// node scripts/codex-acp-audio.mjs /path/to/dist/index.js [--restore]
import fs from 'node:fs';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import assert from 'node:assert/strict';

const file = fs.realpathSync(process.argv[2]);
const pkg = JSON.parse(fs.readFileSync(path.resolve(path.dirname(file), '../package.json')));
assert.equal(pkg.name, '@agentclientprotocol/codex-acp');
assert.equal(pkg.version, '2.14.0');
const backup = file + '.before-audio';
const current = fs.readFileSync(file, 'utf8');
const original = fs.existsSync(backup) ? fs.readFileSync(backup, 'utf8') : current;
function replaceOnce(text, before, after) {
  assert.equal(text.split(before).length, 2, 'Unexpected adapter layout: ' + before);
  return text.replace(before, after);
}
let patched = replaceOnce(original,
  'promptCapabilities: {\n          embeddedContext: true,\n          image: true',
  'promptCapabilities: {\n          embeddedContext: true,\n          image: true,\n          audio: JSON.parse(process.env.CODEX_CONFIG || "{}")?.model === "gpt-6.3-astra"');
patched = replaceOnce(patched, 'case "audio":\n        return null;',
  'case "audio":\n        return { type: "audio", url: "data:" + block.mimeType + ";base64," + block.data };');
patched = replaceOnce(patched, 'new Set(["text", "image", "resource_link", "resource"])',
  'new Set(["text", "image", "audio", "resource_link", "resource"])');
// Do not echo large inline recordings as Markdown links during history replay.
patched = replaceOnce(patched, 'case "image":\n      case "audio":\n        return [{',
  'case "audio":\n        if (input2.url?.startsWith("data:")) return [{ type: "text", text: "[audio]" }];\n      case "image":\n        return [{');
assert.ok(current === original || current === patched, 'Adapter changed since backup');
const target = process.argv[3] === '--restore' ? original : patched;
if (target !== current) {
  const mode = fs.statSync(file).mode & 0o777;
  const tmp = file + '.' + process.pid + '.mjs';
  fs.writeFileSync(tmp, target, {flag:'wx', mode});
  try {
    execFileSync(process.execPath, ['--check', tmp]);
    if (!fs.existsSync(backup)) fs.copyFileSync(file, backup, fs.constants.COPYFILE_EXCL);
    fs.renameSync(tmp, file);
  } finally {
    fs.rmSync(tmp, {force:true});
  }
}
console.log(target === patched ? 'Audio patch installed' : 'Original adapter restored');

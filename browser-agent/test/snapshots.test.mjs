import test from 'node:test';
import assert from 'node:assert/strict';
import { Snapshots } from '../src/snapshots.mjs';
import { ReliableLink } from '../src/reliable-link.mjs';

test('32 MiB snapshot fits the backup transport; one extra byte is rejected', async () => {
  const limit = 32 * 1024 * 1024;
  const snapshot = { sessionId: 'large', messages: [], history: [], text: '' };
  snapshot.text = 'x'.repeat(limit - Buffer.byteLength(JSON.stringify(snapshot)));
  const link = new ReliableLink(() => {}, () => {});
  let uploads = 0, report;
  const backups = new Snapshots({ access: async () => '' }, async frame => {
    uploads++;
    link.send({ type: 'sessions_request', ...frame });
    assert.ok(link.bytes > 32 * 1024 * 1024);
    link.ack(link.sent);
    return { hash: frame.hash };
  }, error => { report = error; });
  try {
    backups.queue(snapshot);
    await backups.flush();
    assert.equal(uploads, 1);
    assert.equal(report, '');
    backups.queue({ ...snapshot, text: snapshot.text + 'x' });
    await backups.flush();
    assert.equal(uploads, 1);
    assert.match(report, /超过 32 MiB/);
  } finally { backups.stop(); link.stop(); }
});

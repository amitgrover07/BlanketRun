import { beforeEach, describe, expect, it, vi } from 'vitest';
import { BlanketRunDB, type OutboxCmd } from './db';
import { Outbox, type SyncResult } from './outbox';

function freshDb() {
  return new BlanketRunDB('test-' + Math.random().toString(16).slice(2));
}

describe('Outbox', () => {
  let db: BlanketRunDB;
  beforeEach(() => { db = freshDb(); });

  it('enqueues a command that shows up as pending', async () => {
    const ob = new Outbox(db, async () => []);
    await ob.enqueue('CONFIRM_DELIVERY', 'r1', { qty: 10 });
    const pending = await ob.pending();
    expect(pending).toHaveLength(1);
    expect(pending[0].type).toBe('CONFIRM_DELIVERY');
  });

  it('replays in device-time order', async () => {
    let seen: OutboxCmd[] = [];
    const ob = new Outbox(db, async (cmds) => { seen = cmds; return cmds.map(c => ok(c.id)); });
    await ob.enqueue('CONFIRM_PICKUP', 'r1', {});
    await new Promise(r => setTimeout(r, 2));
    await ob.enqueue('CONFIRM_DELIVERY', 'r1', {});
    await ob.flush();
    expect(seen.map(c => c.type)).toEqual(['CONFIRM_PICKUP', 'CONFIRM_DELIVERY']);
  });

  it('clears applied + duplicate, surfaces rejected', async () => {
    const onReject = vi.fn();
    const ob = new Outbox(db, async (cmds) => cmds.map((c, i) =>
      i === 0 ? ok(c.id) : { id: c.id, status: 'REJECTED', reason: 'expired' } as SyncResult), onReject);
    await ob.enqueue('CONFIRM_DELIVERY', 'r1', {});
    await new Promise(r => setTimeout(r, 2));
    await ob.enqueue('CONFIRM_DELIVERY', 'r2', {});
    await ob.flush();
    expect(await ob.pending()).toHaveLength(0);   // both removed
    expect(onReject).toHaveBeenCalledWith('expired');
  });

  it('pulls server state before replaying queued commands', async () => {
    const order: string[] = [];
    const ob = new Outbox(
      db,
      async (cmds) => { order.push('sync'); return cmds.map(c => ok(c.id)); },
      () => {},
      async () => { order.push('pull'); },
    );
    await ob.enqueue('CONFIRM_DELIVERY', 'r1', {});
    await ob.flush();
    expect(order).toEqual(['pull', 'sync']);   // pull-first, then replay
  });

  it('keeps the queue when sync throws (offline)', async () => {
    const ob = new Outbox(db, async () => { throw new Error('offline'); });
    await ob.enqueue('CONFIRM_DELIVERY', 'r1', {});
    await ob.flush();
    expect(await ob.pending()).toHaveLength(1);    // retained for retry
  });

  it('is idempotent across a double flush (single-flight + delete)', async () => {
    const sync = vi.fn(async (cmds: OutboxCmd[]) => cmds.map(c => ok(c.id)));
    const ob = new Outbox(db, sync);
    await ob.enqueue('CONFIRM_DELIVERY', 'r1', {});
    await Promise.all([ob.flush(), ob.flush()]);
    expect(await ob.pending()).toHaveLength(0);
  });
});

function ok(id: string): SyncResult { return { id, status: 'APPLIED' }; }

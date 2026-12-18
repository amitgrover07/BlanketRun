import { BlanketRunDB, type OutboxCmd, type OutboxType } from './db';

export interface SyncResult { id: string; status: 'APPLIED' | 'DUPLICATE' | 'REJECTED'; reason?: string }
/** Replays queued commands against the server; the server is the source of truth (ADR-006). */
export type SyncFn = (cmds: OutboxCmd[]) => Promise<SyncResult[]>;

const uuid = () =>
  (globalThis.crypto?.randomUUID?.() ?? `id-${Date.now()}-${Math.random().toString(16).slice(2)}`);

/**
 * Offline command outbox. Commands are queued locally with an idempotency key and replayed in
 * device-time order when back online; the server validates each and we clear on APPLIED/DUPLICATE,
 * surface REJECTED. Claims are never queued — they must be globally consistent (ADR-006).
 */
export class Outbox {
  private flushing = false;
  /**
   * @param pull  pulls latest server state (GET /runs/mine) BEFORE replaying queued commands, so a
   *              mid-route need change or expiry is reconciled first and never missed (architecture §8).
   */
  constructor(private db: BlanketRunDB, private sync: SyncFn,
              private onReject: (reason: string) => void = () => {},
              private pull: () => Promise<void> = async () => {}) {}

  async enqueue(type: OutboxType, runId: string, payload: unknown): Promise<string> {
    const cmd: OutboxCmd = { id: uuid(), type, runId, payload, deviceAt: new Date().toISOString(), attempts: 0 };
    await this.db.outbox.add(cmd);
    return cmd.id;
  }

  async pending(): Promise<OutboxCmd[]> {
    return this.db.outbox.orderBy('deviceAt').toArray();
  }

  async flush(): Promise<void> {
    if (this.flushing) return;         // single-flight
    this.flushing = true;
    try {
      const cmds = await this.pending();
      if (cmds.length === 0) return;
      await this.pull();                 // reconcile server state before replaying (architecture §8)
      const results = await this.sync(cmds);
      for (const r of results) {
        if (r.status === 'APPLIED' || r.status === 'DUPLICATE') {
          await this.db.outbox.delete(r.id);
        } else if (r.status === 'REJECTED') {
          await this.db.outbox.delete(r.id);
          this.onReject(r.reason ?? 'Command rejected by server');
        }
      }
    } catch {
      /* still offline / server error → keep the queue for next time */
    } finally {
      this.flushing = false;
    }
  }
}

import Dexie, { type Table } from 'dexie';

export type OutboxType = 'CONFIRM_PICKUP' | 'CONFIRM_DELIVERY' | 'REPORT_OUTCOME';

export interface OutboxCmd {
  id: string;
  type: OutboxType;
  runId: string;
  payload: unknown;
  deviceAt: string;
  attempts: number;
}

export interface CachedRun {
  runId: string;
  data: unknown;
  cachedAt: string;
}

export class BlanketRunDB extends Dexie {
  outbox!: Table<OutboxCmd, string>;
  runs!: Table<CachedRun, string>;
  constructor(name = 'blanketrun') {
    super(name);
    this.version(1).stores({ outbox: 'id, runId, deviceAt', runs: 'runId' });
  }
}

export const db = new BlanketRunDB();

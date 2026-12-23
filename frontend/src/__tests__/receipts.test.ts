import { describe, expect, it } from 'vitest';
import { demoDatasets, demoLayers } from '../data';
import type { Receipt } from '../data';
import { collectOutcome, receiptNote } from '../receipts';

const run = (changes: Partial<Receipt>): Receipt => ({
  id: 'r', source: 'COLLECT', status: 'STORED', startedAt: '2026-12-22T19:00:00Z', finishedAt: '2026-12-22T19:00:05Z',
  rowCount: 500, duplicateRows: 0, retries: 0, message: null, versionId: 'abc', ...changes,
});

describe('receipts', () => {
  it('describes what happened in one line', () => {
    expect(receiptNote(run({ retries: 2, duplicateRows: 1 }), (id) => id)).toBe('abc · 다시 시도 2번 · 똑같은 행 1건 뺌');
    expect(receiptNote(run({ status: 'FAILED', versionId: null, message: '5쪽: 연결하지 못했습니다.' }), (id) => id))
      .toBe('5쪽: 연결하지 못했습니다.');
    expect(receiptNote(run({ status: 'UNCHANGED', versionId: null }), (id) => id)).toBe('—');
  });

  it('says that the old version stays when a run failed', () => {
    const outcome = collectOutcome(run({ status: 'FAILED', message: '하루 호출 한도를 넘었습니다(코드 22).' }));
    expect(outcome.tone).toBe('warning');
    expect(outcome.text).toContain('코드 22');
    expect(outcome.text).toContain('기존 버전은 그대로');
  });

  it('keeps the demo receipts in step with its versions and its dataset list', () => {
    for (const { layers: [layer] } of demoDatasets) {
      const { receipts, samples } = demoLayers[layer.code];
      expect(receipts.map(({ versionId }) => versionId).filter(Boolean)).toEqual(samples.map(({ versionId }) => versionId));
      expect(receipts.map(({ startedAt }) => startedAt)).toEqual(receipts.map(({ startedAt }) => startedAt).sort().reverse());
      const newest = receipts.find(({ status }) => status !== 'FAILED');
      expect(newest?.finishedAt).toBe(layer.lastReceivedAt);
      expect(newest?.rowCount).toBe(samples[0].featureCount);
    }
  });
});

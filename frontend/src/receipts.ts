import type { Receipt } from './data';

export const RECEIPT_STATUS_LABEL: Record<Receipt['status'], string> = {
  RUNNING: '받는 중', STORED: '새 버전', UNCHANGED: '바뀐 것 없음', FAILED: '실패',
};

export function receiptNote(receipt: Receipt, versionLabel: (id: string) => string): string {
  return [
    receipt.message,
    receipt.versionId && versionLabel(receipt.versionId),
    receipt.retries > 0 && `다시 시도 ${receipt.retries}번`,
    receipt.duplicateRows > 0 && `똑같은 행 ${receipt.duplicateRows}건 뺌`,
  ].filter(Boolean).join(' · ') || '—';
}

export type Outcome = { tone: 'success' | 'error' | 'warning'; text: string };

/** What to tell the person who pressed the button. */
export function collectOutcome(receipt: Receipt): Outcome {
  switch (receipt.status) {
    case 'STORED':
      return { tone: 'success', text: `${receipt.rowCount?.toLocaleString('ko-KR')}건을 받아 새 버전을 만들었습니다. 검증 결과를 확인한 뒤 배포하세요.` };
    case 'UNCHANGED':
      return { tone: 'success', text: '지난번과 내용이 같아 새 버전을 만들지 않았습니다.' };
    case 'FAILED':
      return { tone: 'warning', text: `받지 못했습니다. ${receipt.message ?? ''} 기존 버전은 그대로입니다.` };
    default:
      return { tone: 'warning', text: '아직 받는 중입니다. 잠시 뒤 새로고침하세요.' };
  }
}

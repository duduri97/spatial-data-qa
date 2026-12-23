import { Download, Inbox, LoaderCircle } from 'lucide-react';
import type { LayerSummary } from './catalog';
import { dateLabel, DEMO, versionLabel } from './data';
import type { Receipt } from './data';
import { receiptNote, RECEIPT_STATUS_LABEL } from './receipts';

const SHOWN = 5;
const TONE: Record<Receipt['status'], string> = { RUNNING: '', STORED: 'passed', UNCHANGED: 'passed', FAILED: 'failed' };

interface Props {
  layer: LayerSummary;
  receipts: Receipt[];
  loading: boolean;
  collecting: boolean;
  disabled: boolean;
  onCollect: () => void;
}

export function ReceiptPanel({ layer, receipts, loading, collecting, disabled, onCollect }: Props) {
  return (
    <section className="panel receipts" id="receipts" aria-labelledby="receipts-title">
      <div className="panel-heading">
        <h2 id="receipts-title"><Inbox size={18} />받은 이력</h2>
        {DEMO ? <span className="small-badge">예시 이력</span> : layer.collectable && (
          <button type="button" className="button button-quiet" onClick={onCollect} disabled={disabled}>
            {collecting ? <LoaderCircle size={15} className="spin" /> : <Download size={15} />}
            {collecting ? '받는 중' : '지금 받기'}
          </button>
        )}
      </div>
      {receipts.length ? (
        <div className="table-scroll">
          <table>
            <thead><tr><th scope="col">시각</th><th scope="col">방법</th><th scope="col">결과</th><th scope="col">건수</th><th scope="col">내용</th></tr></thead>
            <tbody>
              {receipts.slice(0, SHOWN).map((receipt) => (
                <tr key={receipt.id}>
                  <td><time dateTime={receipt.startedAt}>{dateLabel(receipt.startedAt)}</time></td>
                  <td>{receipt.source === 'COLLECT' ? '외부 API' : '파일 올림'}</td>
                  <td><span className={`status-label ${TONE[receipt.status]}`}>{RECEIPT_STATUS_LABEL[receipt.status]}</span></td>
                  <td>{receipt.rowCount?.toLocaleString('ko-KR') ?? '—'}</td>
                  <td className="receipt-note">{receiptNote(receipt, versionLabel)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ) : <p className="table-empty">{loading ? '이력을 불러오는 중입니다.' : '아직 받은 적이 없습니다.'}</p>}
    </section>
  );
}

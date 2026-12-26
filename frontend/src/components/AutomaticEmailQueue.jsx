import React, { useCallback, useEffect, useState } from 'react';
import { istTime } from './academics/AcademicUI';
import { emailService } from '../services/emailService';

const SIZE = 5;
const STATES = { WAITING: 'Waiting', RUNNING: 'Being sent', FAILED: 'Not sent' };

/** Automatic emails that still wait or could not be sent, for administrators. */
export default function AutomaticEmailQueue() {
  const [page, setPage] = useState(0);
  const [data, setData] = useState(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(null);

  const load = useCallback(async () => {
    try {
      const next = await emailService.getAutomaticEmails(page, SIZE);
      if (page > 0 && !next.items.length) {
        setPage(page - 1);
        return;
      }
      setData(next);
      setError('');
    } catch (failure) {
      setError(failure.message);
    }
  }, [page]);
  useEffect(() => { load(); }, [load]);

  const retry = async (id) => {
    setBusy(id);
    try {
      await emailService.retryAutomaticEmail(id);
      await load();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(null);
    }
  };

  if (!error && !data?.totalItems) return null;
  return (
    <section aria-label="Automatic emails that were not sent yet" style={{ fontSize: '0.8rem' }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: '0.5rem' }}>
        <strong>Automatic emails not sent yet{data ? ` (${data.totalItems})` : ''}</strong>
        <button type="button" className="btn-secondary btn-sm" onClick={load}>Refresh</button>
      </div>
      {error && <p role="alert" style={{ color: '#b91c1c', margin: '0.4rem 0' }}>{error}</p>}
      <ul style={{ listStyle: 'none', margin: '0.4rem 0', padding: 0 }}>
        {(data?.items || []).map((item) => (
          <li key={item.id} style={{ display: 'flex', gap: '0.5rem', alignItems: 'center', justifyContent: 'space-between', padding: '0.4rem 0', borderTop: '1px solid #f1f5f9' }}>
            <div style={{ minWidth: 0, overflowWrap: 'anywhere' }}>
              <strong>{item.studentId}</strong> · {item.week}{item.subject ? ` · ${item.subject}` : ''} · {STATES[item.state] || item.state}
              <div style={{ color: '#64748b' }}>
                {item.message}{item.state === 'WAITING' && item.attempts > 0 ? ` Next attempt ${istTime(item.nextAt)}.` : ''}
              </div>
            </div>
            {item.state === 'FAILED' && (
              <button type="button" className="btn-secondary btn-sm" disabled={busy != null} onClick={() => retry(item.id)}>
                {busy === item.id ? 'Starting…' : 'Try again'}
              </button>
            )}
          </li>
        ))}
      </ul>
      {data?.totalItems > SIZE && (
        <div style={{ display: 'flex', gap: '0.5rem', alignItems: 'center' }}>
          <button type="button" className="btn-secondary btn-sm" disabled={page === 0} onClick={() => setPage(page - 1)}>Previous</button>
          <span>Page {page + 1} of {Math.ceil(data.totalItems / SIZE)}</span>
          <button type="button" className="btn-secondary btn-sm" disabled={(page + 1) * SIZE >= data.totalItems} onClick={() => setPage(page + 1)}>Next</button>
        </div>
      )}
    </section>
  );
}

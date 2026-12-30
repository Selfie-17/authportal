import React, { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { ACADEMIC_API, academicData } from '../../services/academicsService';
import { useBackgroundTick } from '../../utils/useBackgroundTick';

/** Finished AI evaluations that wait for this teacher. They become marks only after the teacher's approval. */
export default function WaitingDrafts() {
  const [count, setCount] = useState(0);
  const tick = useBackgroundTick();
  useEffect(() => {
    const controller = new AbortController();
    academicData(`${ACADEMIC_API}/submissions/students?status=AI_DRAFT&page=0&size=1&options=false`, { signal: controller.signal })
      .then((data) => setCount(data.totalRows || 0))
      .catch(() => {}); // the table below shows its own errors
    return () => controller.abort();
  }, [tick]);
  if (!count) return null;
  return <div className="alert-message success" role="status" style={{ marginBottom: '1.25rem' }}>
    <span aria-hidden="true">📝</span>
    <div><strong>{count} AI {count === 1 ? 'report waits' : 'reports wait'} for your review.</strong> They are marked “AI” in the table below. Open one there to read it and to approve the marks.</div>
    <Link to="/submissions?status=AI_DRAFT" className="btn-secondary" style={{ marginLeft: 'auto' }}>Open reports</Link>
  </div>;
}

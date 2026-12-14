import React, { useState } from 'react';
import '../styles/profile-avatar.css';

function AvatarPhoto({ source, lazy }) {
  const [status, setStatus] = useState('loading');

  if (status === 'failed') return null;

  return <img
    className="profile-avatar-image"
    data-ready={status === 'loaded'}
    src={source}
    alt=""
    referrerPolicy="no-referrer"
    loading={lazy ? 'lazy' : 'eager'}
    decoding="async"
    onLoad={() => setStatus('loaded')}
    onError={() => setStatus('failed')}
  />;
}

export default function ProfileAvatar({ source, name, className = '', style, lazy = true }) {
  const url = typeof source === 'string' ? source.trim() : '';
  const fallback = name?.trim().split(/\s+/).slice(0, 2)
    .map((word) => word.charAt(0).toUpperCase()).join('') || 'U';

  return <span className={`profile-avatar ${className}`} aria-hidden="true" style={style}>
    {fallback}
    {url && <AvatarPhoto key={url} source={url} lazy={lazy} />}
  </span>;
}

import React from 'react';

/**
 * Compact SaaS-style Admin Metric Card.
 * Displays category icon, title, large count value, and descriptive subtitle.
 * Supports optional interactive filter mode when onClick is supplied.
 */
export default function AdminStatCard({
  icon,
  label,
  value,
  subtitle,
  accentColor = 'var(--color-primary)',
  onClick = null,
  isActive = false,
  activeBadge = 'Active Filter',
}) {
  const cardContent = (
    <>
      <div className="admin-stat-top">
        <div className="admin-stat-icon" style={{ backgroundColor: `${accentColor}15`, color: accentColor }}>
          {icon}
        </div>
        <span className="admin-stat-label">{label}</span>
        {onClick && isActive && (
          <span className="admin-stat-active-badge" style={{ color: accentColor, borderColor: `${accentColor}40`, backgroundColor: `${accentColor}12` }}>
            {activeBadge}
          </span>
        )}
      </div>
      <div className="admin-stat-value" style={{ color: accentColor }}>
        {value ?? 0}
      </div>
      {subtitle && <p className="admin-stat-subtitle">{subtitle}</p>}
    </>
  );

  if (onClick) {
    return (
      <button
        type="button"
        onClick={onClick}
        className={`admin-stat-card clickable ${isActive ? 'active-filter' : ''}`}
        style={{ '--card-accent': accentColor }}
        aria-pressed={isActive}
      >
        {cardContent}
      </button>
    );
  }

  return (
    <div className="admin-stat-card" style={{ '--card-accent': accentColor }}>
      {cardContent}
    </div>
  );
}

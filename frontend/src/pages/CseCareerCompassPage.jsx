import React from 'react';
import Navbar from '../components/Navbar';
import '../styles/portal.css';

const CSE_CAREER_COMPASS_URL = 'https://claude.ai/artifact/WmNjeMmVLTg6tW5eUSokCQ#specialized';

/**
 * Student launch hub card for the external CSE Career Compass portal.
 */
export default function CseCareerCompassPage() {
  const handleVisitSite = () => {
    window.open(CSE_CAREER_COMPASS_URL, '_blank', 'noopener,noreferrer');
  };

  return (
    <div className="portal-layout">
      <Navbar />

      <main className="portal-container career-compass-stage">
        <section className="career-compass-card" aria-labelledby="careerCompassTitle">
          <div className="career-compass-card-top">
            <div className="career-compass-header-left">
              <div className="career-compass-icon-badge" aria-hidden="true">
                <svg viewBox="0 0 24 24" width="24" height="24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
                  <circle cx="12" cy="12" r="10"></circle>
                  <polygon points="16.24 7.76 14.12 14.12 7.76 16.24 9.88 9.88 16.24 7.76"></polygon>
                </svg>
              </div>
              <div>
                <h2 id="careerCompassTitle" className="career-compass-title">
                  CSE Career Compass
                </h2>
                <p className="career-compass-subtitle">Your career preparation hub</p>
              </div>
            </div>

            <span className="career-compass-status">
              <span className="career-compass-status-dot" aria-hidden="true"></span>
              Available
            </span>
          </div>

          <p className="career-compass-description">
            Explore career paths, develop technical skills, prepare for placements, and track your professional growth.
          </p>

          <button
            type="button"
            className="career-compass-cta"
            onClick={handleVisitSite}
          >
            <span className="career-compass-cta-content">
              <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                <circle cx="12" cy="12" r="10"></circle>
                <polygon points="16.24 7.76 14.12 14.12 7.76 16.24 9.88 9.88 16.24 7.76"></polygon>
              </svg>
              <span>Explore Career Compass</span>
            </span>
            <svg className="career-compass-cta-arrow" viewBox="0 0 24 24" width="17" height="17" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
              <path d="M18 13v6a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h6"></path>
              <polyline points="15 3 21 3 21 9"></polyline>
              <line x1="10" y1="14" x2="21" y2="3"></line>
            </svg>
          </button>
        </section>
      </main>
    </div>
  );
}

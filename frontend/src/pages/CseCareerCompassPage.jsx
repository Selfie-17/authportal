import React from 'react';
import { useNavigate } from 'react-router-dom';
import Navbar from '../components/Navbar';
import { authService } from '../services/authService';
import { careerCompassService } from '../services/careerCompassService';
import '../styles/portal.css';

const CSE_CAREER_COMPASS_URL = 'https://claude.ai/artifact/WmNjeMmVLTg6tW5eUSokCQ#specialized';

/**
 * Student launch hub card for CSE Career Compass.
 * Students see only the launch card. Admins see the launch card with a separate
 * "View Analytics" button that opens the dedicated analytics page.
 */
export default function CseCareerCompassPage() {
  const navigate = useNavigate();
  const currentUser = authService.getAuthUser();
  const isAdmin = currentUser?.role === 'ADMIN';

  const handleVisitSite = async () => {
    window.open(CSE_CAREER_COMPASS_URL, '_blank', 'noopener,noreferrer');

    try {
      await careerCompassService.recordClick();
    } catch (err) {
      console.warn('Could not record Career Compass click:', err.message);
    }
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

          <div className="career-compass-actions">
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
                <span>{isAdmin ? 'Open Career Compass' : 'Explore Career Compass'}</span>
              </span>
              <svg className="career-compass-cta-arrow" viewBox="0 0 24 24" width="17" height="17" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                <path d="M18 13v6a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h6"></path>
                <polyline points="15 3 21 3 21 9"></polyline>
                <line x1="10" y1="14" x2="21" y2="3"></line>
              </svg>
            </button>

            {isAdmin && (
              <button
                type="button"
                className="career-compass-analytics-toggle"
                onClick={() => navigate('/cse-career-compass/analytics')}
              >
                <svg viewBox="0 0 24 24" width="17" height="17" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                  <line x1="18" y1="20" x2="18" y2="10"></line>
                  <line x1="12" y1="20" x2="12" y2="4"></line>
                  <line x1="6" y1="20" x2="6" y2="14"></line>
                </svg>
                <span>View Analytics</span>
              </button>
            )}
          </div>
        </section>
      </main>
    </div>
  );
}

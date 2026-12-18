# AuthPortal Frontend UI Design System Specification

> **Document Scope:** Factual extraction of the existing frontend visual design system implemented in `frontend/index.html`, `frontend/package.json`, global/feature stylesheets (`frontend/src/styles/*.css`), layout shells, reusable UI primitives, and page components.  
> **Architecture Reality:** The frontend uses **React 19** (`^19.0.0`), **Vite 6** (`^6.0.0`), and **React Router DOM 7** (`^7.1.0`) with **custom hand-authored CSS stylesheets** (`index.css`, `auth.css`, `portal.css`, `academics.css`, `student-roster.css`, `profile-avatar.css`). **No Tailwind CSS**, **no Framer Motion**, and **no external UI/theme provider** are installed or used.

---

## 1. Implementation Stack & Stylesheet Architecture

| Layer | Implementation Details | File Location |
|---|---|---|
| HTML Document & Fonts | Light color scheme (`<meta name="color-scheme" content="light">`), Google Fonts `Inter` (`400`, `500`, `600`, `700`) | `frontend/index.html` |
| Design Tokens & Reset | CSS custom properties (`:root`), CSS reset (`box-sizing: border-box; margin: 0; padding: 0`), ambient body gradient | `frontend/src/styles/index.css` |
| Auth Gateway Styles | Centered auth container, brand mark, auth card, inputs, `.btn-primary`, `.btn-google`, `.alert-error/success` | `frontend/src/styles/auth.css` |
| Core Portal Styles (10,923 lines) | Top hamburger bar, slide-out drawer, dashboards, forms, dropzones, tables, modals, PDF/OCR viewers, email reports, Career Compass | `frontend/src/styles/portal.css` |
| Academics Module Styles | Shared admin/teacher/student academic layout, summary stat grid, tabs, forms, tables, and student lab workspace | `frontend/src/styles/academics.css` |
| Student Roster Styles | Admin student roster table, filter bar, status pills, monospace student IDs, native `<dialog>` editor | `frontend/src/styles/student-roster.css` |
| Avatar Utility Styles | Layered avatar wrapper with async `<img>` fade-in (`data-ready="true"`) and fallback initials | `frontend/src/styles/profile-avatar.css` |
| Global Import Order | `main.jsx` imports `index.css`; `App.jsx` imports `index.css`, `auth.css`, `portal.css`; `AcademicUI.jsx` imports `academics.css`; `StudentRosterPage.jsx` imports `student-roster.css` | `frontend/src/main.jsx`, `frontend/src/App.jsx` |

---

## 2. Color Palette (with HEX & RGBA Values)

### A. Brand & Primary / Accent Colors

| Token / Usage | HEX / Value | Source Location |
|---|---|---|
| `--color-primary` (Auth & Core Blue) | `#3B82F6` | `index.css:10` |
| `--color-primary-hover` (Active Brand Blue) | `#2563EB` | `index.css:11` |
| Primary Button Dark Stop / Hover End | `#1D4ED8` | `portal.css:556, 5435` |
| Deep Brand Blue (Headers, Active Nav/Buttons) | `#1E40AF` | `portal.css:339, 2140, 6802` |
| `--color-primary-light` (Active Tint Background) | `#EFF6FF` | `index.css:12` |
| Soft Blue Border / Accent Ring | `#DBEAFE` / `#BFDBFE` / `#93C5FD` | `portal.css:344, 175, 2074` |
| `--color-accent` (Indigo Secondary Brand) | `#6366F1` | `index.css:13` |
| Admin Secondary / Gemini Purple | `#4F46E5` → `#7C3AED` | `portal.css:5474` |
| Ollama Upload Warm Orange/Amber | `#EA580C` → `#D97706` | `portal.css:5507` |

### B. Surfaces & Backgrounds

| Element | Background Value | Source Location |
|---|---|---|
| `--color-bg` / `--color-bg-subtle` *(unused as dark page bg)* | `#0F172A` / `#1E293B` | `index.css:15-16` |
| Document `body` | `#F1F5F9` + dual radial ambient washes (`rgba(59,130,246,0.08)` top-left, `rgba(99,102,241,0.08)` bottom-right) | `index.css:62-65` |
| Portal Shell (`.portal-layout`, `.portal-page-container`) | `#F8FAFC` + dual radial washes (`rgba(59,130,246,0.04-0.05)`, `rgba(99,102,241,0.04-0.05)`) | `portal.css:10-13, 9715-9718` |
| Sticky Top Bar (`.hamburger-top-bar`) | `rgba(255, 255, 255, 0.92)` with `backdrop-filter: blur(12px)` | `portal.css:7233-7235` |
| Sidebar Drawer (`.portal-sidebar-drawer`) & Cards (`--color-card-bg`) | `#FFFFFF` | `portal.css:209, 7428`, `index.css:17` |
| Sidebar User Card & Footer | `#F8FAFC` (header user card), `#FAFAFA` (footer) | `portal.css:7496, 7623` |
| Secondary Filter Strips / Table Heads | `#FAFAFA` (`.admin-filters-bar`, `.roster-filters`, `.pagination-bar`), `#F8FAFC` (`.modern-table thead`, `.portal-table th`, `.filter-bar`, `--color-input-bg`) | `portal.css:604, 675, 2603, 2682, 3005`, `student-roster.css:90` |
| Modal Backdrop Overlays | `rgba(15, 23, 42, 0.45)` (sidebar), `rgba(15, 23, 42, 0.55)` (`roster-dialog`), `rgba(15, 23, 42, 0.60-0.65)` (portal/admin modals) | `portal.css:5549, 7406, 10236`, `student-roster.css:175` |

### C. Typography Colors

| Role | HEX | Usage |
|---|---|---|
| `--color-text-main` (Primary Heading & Strong Text) | `#0F172A` | Page titles, card headers, bold metric values, active links |
| Body Copy / Control Text | `#1E293B` / `#334155` | Navigation names, labels, table cell copy, dropdown labels |
| Secondary / Neutral Nav | `#475569` | Inactive sidebar/tab links, table headers, secondary metadata |
| `--color-text-muted` (Subtitles & Helper Text) | `#64748B` | Subtitles, card descriptions, pagination summary, empty states |
| Placeholder / Subtle Meta | `#94A3B8` | Input placeholders, dropdown section labels, disabled icon states, `.form-hint` |
| `--color-text-inverse` | `#FFFFFF` | Primary/gradient buttons, brand logo glyph, active pagination button |

### D. Border Colors

| Context | HEX / Value | Source Location |
|---|---|---|
| `--color-card-border` (Primary Card & Divider Border) | `#E2E8F0` | `index.css:18`, `portal.css:210, 2456` |
| Subtle Internal Header/Row Divider | `#F1F5F9` | `portal.css:2580, 2698, 7448` |
| `--color-input-border` (Inputs, Selects, Secondary Buttons) | `#CBD5E1` | `index.css:25`, `portal.css:304, 569, 2630` |
| Hover Border (Inputs / Secondary Controls) | `#94A3B8` | `auth.css:241`, `portal.css:580, 2637` |
| `--color-input-border-focus` | `#3B82F6` (or `#2563EB` in profile/academics) | `index.css:26`, `portal.css:313, 6947` |
| Focus Halo (`--color-input-focus-ring`) | `rgba(59, 130, 246, 0.15)` | `index.css:27`, `portal.css:315, 2642` |

### E. Semantic Status, Role & Accent Colors

| Semantic Category | Background | Border | Text / Accent | Location |
|---|---|---|---|---|
| **Success / Submitted / Active / Connected** | `#F0FDF4` / `#DCFCE7` / `#ECFDF5` | `#BBF7D0` / `#A7F3D0` / `#86EFAC` | `#15803D` / `#166534` / `#047857` / Dot `#10B981` or `#16A34A` or `#22C55E` | `portal.css:635, 751, 2840, 10545, 10803`, `academics.css:555` |
| **Error / Missing / Disabled Account** | `#FEF2F2` / `#FEE2E2` | `#FECACA` / `#FCA5A5` | `#B91C1C` / `#DC2626` / `#991B1B` / Icon `#EF4444` | `index.css:29-31`, `portal.css:745, 761, 2850, 10550` |
| **Warning / Late / Pending** | `#FEF3C7` / `#FFFBEB` / `#FFEDD5` | `#FDE68A` | `#B45309` / `#92400E` / `#C2410C` / Stat `#CA8A04` / `#F59E0B` | `portal.css:1841, 8505, 10559`, `academics.css:561` |
| **Info / Revised / Active Filter** | `#F0F9FF` / `#EFF6FF` / `#E0E7FF` | `#BAE6FD` / `#BFDBFE` / `#C7D2FE` | `#0369A1` / `#1D4ED8` / `#4338CA` | `index.css:33-35`, `portal.css:338, 640, 249` |
| **Role Badge: STUDENT** | `#EFF6FF` | `#BFDBFE` | `#1D4ED8` (`.role-badge-student`) / `#2563EB` (`.portal-user-role.student`) | `portal.css:173, 2777` |
| **Role Badge: TEACHER** | `#F0FDF4` (`.role-badge-teacher`) / `#FDF2F8` (`.portal-user-role.teacher`) | `#BBF7D0` / `#FBCFE8` | `#15803D` / `#DB2777` | `portal.css:179, 2784` |
| **Role Badge: ADMIN** | `#FAF5FF` (`.role-badge-admin`) / `#F5F3FF` (`.portal-user-role.admin`) | `#E9D5FF` / `#DDD6FE` | `#7E22CE` / `#7C3AED` | `portal.css:185, 2790` |
| **Teacher Stat Accents** | `#EFF6FF`, `#F0FDF4`, `#FEFCE8`, `#FAF5FF` | — | `#2563EB`, `#16A34A`, `#CA8A04`, `#9333EA` | `portal.css:1830-1848` |
| **Admin Stat Accents (`AdminDashboardPage`)** | `${accentColor}15` (`8%` tint) | `${accentColor}40` | `#2563EB`, `#3B82F6`, `#10B981`, `#8B5CF6`, `#F59E0B`, `#06B6D4` | `AdminStatCard.jsx:21`, `AdminDashboardPage.jsx:602-637` |

### F. Gradients & Box Shadows

| Effect | Value | Applied To |
|---|---|---|
| Primary Brand Logo Gradient | `linear-gradient(135deg, #3B82F6 0%, #6366F1 100%)` | `.auth-logo-icon`, `.portal-logo-icon`, `.sidebar-user-avatar-placeholder` |
| Header Accent Top Strip | `linear-gradient(90deg, #3B82F6 0%, #6366F1 100%)` | `.academic-heading::before` (`3px` height) |
| Portal CTA Button Gradient | `linear-gradient(135deg, #3B82F6 0%, #2563EB 100%)` (hover `#2563EB → #1D4ED8`) | `.btn-primary` (`portal.css:540`), `.career-compass-cta` |
| Admin Primary Button Gradient | `linear-gradient(135deg, #2563EB 0%, #1D4ED8 100%)` (hover `#1D4ED8 → #1E40AF`) | `.btn-admin-add-user` |
| `--shadow-sm` | `0 1px 2px 0 rgb(0 0 0 / 0.05)` | Compact controls & subtle cards |
| `--shadow-md` | `0 4px 6px -1px rgb(0 0 0 / 0.1), 0 2px 4px -2px rgb(0 0 0 / 0.1)` | Elevated cards (`portal-card`: `0.05` / `0.03` alpha variant) |
| `--shadow-lg` | `0 10px 25px -5px rgb(0 0 0 / 0.1), 0 8px 10px -6px rgb(0 0 0 / 0.1)` | Dropdowns (`.action-dropdown-menu`) |
| `--shadow-card` | `0 20px 40px -15px rgba(15, 23, 42, 0.08), 0 0 1px 1px rgba(15, 23, 42, 0.05)` | `.auth-card` |
| Modal & Drawer Shadows | `0 25px 50px -12px rgba(0, 0, 0, 0.25)` (drawer), `0 25px 50px -12px rgba(15, 23, 42, 0.28)` (portal modals) | `.portal-sidebar-drawer`, `.email-modal-content` |

---

## 3. Typography Specifications

### A. Font Families
- **UI Sans Stack (`--font-family`):** `'Inter', -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, Oxygen, Ubuntu, Cantarell, sans-serif` (`index.css:7`)
- **Loaded Weights (`index.html:14`):** `400`, `500`, `600`, `700` *(Note: `800` is declared in CSS on display headings and KPI numbers; browsers synthesize or substitute weight `700` since `800` is not in the Google Fonts URL).*
- **Monospace Stack (IDs, Codes, Emails, ZIP Badges):** `ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace` (`portal.css:2137, 2760, 10140`, `student-roster.css:116`)

### B. Type Scale

| Role | Size | Weight | Line Height | Tracking / Case | Source Selector |
|---|---|---|---|---|---|
| Page Title (Core Portal) | `1.75rem` (`28px`) | `800` | default (`1.5`) / `1.2` | `-0.02em` | `.page-intro h2`, `.email-page-title` |
| Page Title (Academics Fluid) | `clamp(1.5rem, 3vw, 1.85rem)` | `800` | `1.2` | `-0.025em` | `.academic-heading .portal-title` |
| Auth Brand Wordmark | `1.5rem` (`24px`) | `700` | — | `-0.025em` | `.auth-brand-name` |
| KPI Metric Values (Admin) | `1.85rem` (`29.6px`) | `800` | `1` | `tabular-nums` in `.academic-summary` | `.admin-stat-value` |
| KPI Metric Values (Teacher) | `1.35rem` (`21.6px`) | `700` | `1.2` | — | `.teacher-stat-val` |
| Card / Auth / Modal Title | `1.15rem` – `1.25rem` (`18.4px–20px`) | `600`–`800` | `1.25`–`1.3` | `-0.015em` | `.portal-card-title`, `.auth-card-title`, `.admin-modal-title`, `.academic-panel-head h2` |
| Body Copy / General Input | `0.875rem` – `0.95rem` (`14px–15.2px`) | `400`–`500` | `1.5` | Normal | `body`, `.form-input`, `.portal-table`, `.modern-table` |
| Form Labels | `0.825rem` – `0.875rem` (`13.2px–14px`) | `500`–`600` | — | Normal | `.form-label`, `.admin-modal-label`, `.academic-field` |
| Button Labels | `0.84rem` – `0.95rem` | `600` | — | `white-space: nowrap` | `.btn-primary`, `.btn-secondary`, `.btn-admin-add-user` |
| Table Headers & Stat Eyebrows | `0.75rem` – `0.8rem` (`12px–12.8px`) | `600`–`700` | — | `uppercase`, `letter-spacing: 0.04em–0.06em` | `.modern-table th`, `.admin-stat-label`, `.sidebar-section-title` |
| Badges / Micro Tags | `0.68rem` – `0.8rem` | `600`–`700` | `1.4` | Often `uppercase`, `0.02em–0.05em` | `.role-badge`, `.status-tag`, `.academic-status`, `.brand-role-tag` |
| Helper / Hints / Subtext | `0.725rem` – `0.825rem` | `400`–`500` | `1.4` | Normal | `.field-helper-text`, `.form-hint`, `.admin-stat-subtitle`, `.pagination-summary` |

---

## 4. Layout System & Dimensions

### A. Navigation Shell (Universal across Authenticated Pages)
All authenticated views render `<Navbar />`, which re-exports `<Sidebar />` (`Navbar.jsx:8-10`):
- **Sticky Top Bar (`.hamburger-top-bar`):**
  - Position: `sticky; top: 0; z-index: 100;`
  - Inner container (`.hamburger-top-content`): `max-width: 1400px; margin: 0 auto; padding: 0.65rem 1.25rem;`
  - Hamburger trigger button (`.hamburger-trigger-btn`): `42px × 42px`, `border-radius: 10px`, three `20px × 2px` bars (`#334155`).
  - Mini logo icon (`.portal-logo-icon.mini`): `32px × 32px`, `border-radius: 8px`, brand glyph `"C"`.
  - User pill (`.hamburger-user-pill`): `border-radius: 9999px`, `28px × 28px` avatar + first name (`0.82rem`, `600`).
- **Slide-out Navigation Drawer (`.portal-sidebar-drawer`):**
  - Position: `fixed; top: 0; left: 0; z-index: 1001; height: 100vh;`
  - Width: `310px` (`max-width: 85vw`), backdrop `.sidebar-backdrop` at `z-index: 1000` with `blur(4px)`.
  - Internal padding: Header `1.25rem 1.25rem 1rem`, User Card `1rem 1.25rem`, Nav `1.25rem 1rem` (`gap: 0.35rem`), Nav Items `0.75rem 0.85rem` (`border-radius: 10px`), Footer `1.25rem`.
  - Icons: `20px × 20px` Lucide-style inline `<svg stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">`.

### B. Main Content Containers & Widths

| Route / Context | Container Class | Max Width | Padding |
|---|---|---|---|
| Auth Gateway (`/login`, `/register`) | `.auth-container` → `.auth-card-wrapper` | `440px` centered | `2rem 1rem` |
| Standard Portal, Admin Console, Career Compass Analytics, Academics, Student Roster | `.portal-container` | `1200px` centered | `2rem 1.5rem 4rem` (`academics`: `clamp(1.25rem,3vw,2rem) clamp(1rem,3.5vw,1.5rem) 4rem`) |
| Profile Dashboard (`/profile`) | `.portal-container.profile-container` | `1060px` | `1.5rem 1.25rem 4rem` |
| CSE Career Compass Launch Stage | `.career-compass-card` inside `.career-compass-stage` | `520px` (`920px` for admin stage wrapper) | Card `1.75rem`; Stage `min-height: calc(100vh - 96px)` |
| Email Reports Center (`/email-reports`) | `.email-reports-main` / `.email-reports-page` | `1360px` / `1440px` | `2rem 1.5rem 5rem` / `1.75rem 2rem 3rem` |
| Teacher Evaluation Grid (`/teacher`) | `.portal-container.teacher-eval-page` | `1440px` | `2rem 1.5rem 4rem` |

### C. Grid Patterns
- **Form Grid (`.portal-form-grid`):** `repeat(5, 1fr)`, `gap: 1.25rem` → collapses to `1fr` at `<= 768px`.
- **Stat Cards Grid:**
  - `.admin-stats-grid`: `repeat(auto-fit, minmax(200px, 1fr))`, `gap: 1rem`, `margin-bottom: 2rem`.
  - `.teacher-stats-bar`: `repeat(auto-fit, minmax(220px, 1fr))`, `gap: 1rem`.
  - `.academic-summary`: `repeat(4, minmax(0, 1fr))` (`2 col` at `<= 820px`, `1 col` at `<= 520px`).
  - `.career-compass-metrics-grid`: `repeat(2, minmax(0, 1fr))` (`1 col` at `<= 640px`).
- **Profile Dashboard Grid (`.profile-dashboard-grid`):** `minmax(0, 1.35fr) minmax(0, 1fr)`, `gap: 1.5rem` (`1fr` at `<= 860px`).
- **Student Assigned Lab Workspace (`.student-lab-workspace`):** `minmax(250px, 300px) minmax(0, 1fr)`, `gap: 1.25rem` (`1fr` at `<= 900px`).

---

## 5. Component Styling Specifications

| Component | Classes / Selectors | Key Visual Specifications |
|---|---|---|
| **Primary Buttons** | `.btn-primary`, `.btn-admin-add-user`, `.career-compass-cta` | `auth.css`: full-width `#3B82F6`, `6px` radius. `portal.css:539`: gradient `#3B82F6 → #2563EB`, `8px` radius, `0.75rem 1.5rem`. `.btn-admin-add-user`: `height: 38px`, `padding: 0 0.95rem`, gradient `#2563EB → #1D4ED8`, `8px` radius, `white-space: nowrap`, `width: auto !important`. |
| **Secondary / OAuth Buttons** | `.btn-secondary`, `.btn-google`, `.career-compass-analytics-toggle` | White `#FFFFFF` (or `#F8FAFC`), `1px solid #CBD5E1`, `#334155` text, `8px` radius (`6px` in `auth.css`, `10px` on Career Compass toggle). |
| **Cards & Stat Cards** | `.portal-card`, `.admin-stat-card`, `.teacher-stat-card`, `.academic-panel` | White `#FFFFFF`, `1px solid #E2E8F0`, `14px` radius (`12px` on stat cards & `.career-compass-card`). `.admin-stat-card` has a `3px` top colored accent strip via `::before`, `36px × 36px` tinted icon badge, uppercase label, bold value (`1.85rem`). |
| **Input Fields & Textareas** | `.form-input`, `.admin-modal-input`, `.academic-field :is(input,select,textarea)` | `background: #F8FAFC` (or `#FFFFFF` in modals/profile), `1px solid #CBD5E1`, `8px` radius (`6px` in `auth.css`), focus switches background to `#FFFFFF` with `#3B82F6` border + `0 0 0 3px rgba(59,130,246,0.15)`. Profile inputs use `height: 40px; border: 1.5px solid #CBD5E1`. |
| **Search Bars** | `.admin-search-wrapper` / `.admin-search-input`, `.filter-search-input-wrapper` | Left icon pinned at `left: 0.85rem` (`#94A3B8`, `pointer-events: none`), input `padding: 0.65rem 2.2rem 0.65rem 2.4rem`, clear `✕` button at `right: 0.65rem` (`.btn-clear-search`). |
| **Dropdowns & Action Menus** | `.form-select`, `.admin-role-select`, `.action-menu-container` / `.action-dropdown-menu` | `action-dropdown-menu`: `width: 200px`, `#FFFFFF`, `1px solid #CBD5E1`, `10px` radius, `--shadow-lg`, `padding: 0.4rem`, `z-index: 100`. Trigger button: `32px × 32px`, `6px` radius. |
| **Tables** | `.portal-table`, `.modern-table`, `.academic-table`, `.spreadsheet-container` | Full-width collapse, `#F8FAFC` `thead` (`0.75rem`, `700`, `uppercase`, `0.05em` tracking, `#475569`), cell padding `0.85rem–1rem 1.25rem`, `#F1F5F9` row dividers, `#F8FAFC` row hover. Wrapped in `overflow-x: auto` container. |
| **Modals & Native Dialogs** | `.admin-modal-overlay/card`, `.email-modal-overlay/content`, `.portal-modal-backdrop`, `<dialog class="roster-dialog">` | Centered flex overlay (`rgba(15,23,42,0.60-0.65)` + `backdrop-filter: blur(4px–5px)`). Card `#FFFFFF`, `14px` radius, `max-width: 480px–540px` (`900px` batch modal), `f8fafc` header/footer separated by `#F1F5F9` or `#E2E8F0`. |
| **Tabs** | `.portal-tabs-bar` (underline), `.admin-tabs-nav` (underline), `.email-nav-tabs` (pill bar), `.academic-tabs` (pill bar) | Underline tabs use `2px` (`#2563EB`) active bottom indicator on `#E2E8F0` hairline. Pill tabs (`academics`, `career-compass-filter-pills`, `email-nav-tabs`) wrap buttons in `#F1F5F9`/`#FFFFFF` (`10px` radius) with elevated `#FFFFFF` active pill (`#2563EB` text). |
| **Badges & Pills** | `.role-badge`, `.status-badge-pill`, `.status-tag`, `.academic-status`, `.roster-status`, `.smtp-status-pill` | `.role-badge` (`6px` radius, `0.75rem`, `700`), `.status-badge-pill` (`9999px` pill + `7px` status dot), `.status-tag` (`6px` or `9999px` pill, `1px` semantic border). |
| **Alerts & Toast Notices** | `.alert-message`, `.alert-error/success`, `.profile-alert`, `.oauth-notice`, `.portal-toast` | Inline banners: `8px` radius (`6px` in `auth.css`), `0.75rem–0.85rem 0.9rem–1.25rem`, `1px` semantic border, flex icon + text. *(Note: `.portal-toast` has JSX usage in `EmailReportsPage.jsx` but no CSS definition.)* |
| **Pagination** | `.pagination-bar` (`Pagination.jsx`) | Flex `space-between`, `#FAFAFA` bg, `border-top: 1px solid #E2E8F0`, `1rem 1.75rem`. Summary left; `32px × 32px` buttons (`6px` radius, active `#2563EB` solid blue) right. |
| **Loading States** | `PageLoadingFallback`, `.spinner`, `.academic-state`, `.pdf-loading-card` | Dual spinner patterns: `18px` `2px` white/translucent ring in auth (`700ms`), `38px` `3px` `#E2E8F0` + `#2563EB` ring in modals (`800ms`), centered `#64748B` `"Loading…"` or emoji `⏳` fallback. |
| **Empty States** | `.empty-state`, `.roster-state`, `.side-by-side-empty-report`, `.pdf-missing-card` | Centered `3rem–3.5rem 1.5rem` padding, `2.5rem` dimmed icon (`opacity: 0.7`), `1rem–1.15rem` bold `#0F172A`/`#1E293B` title, `0.85rem–0.875rem` `#64748B` body (`max-width: 400px`). |

---

## 6. Hover, Focus, Transitions & Animations

- **No JS Animation Libraries:** All motion is implemented via native CSS `transition` and `@keyframes` (`prefers-reduced-motion: reduce` respected in `academics.css`).
- **Standard Timing Tokens:** `--transition-fast: 150ms ease`, `--transition-normal: 250ms ease`; sidebar/modal ease curve `cubic-bezier(0.16, 1, 0.3, 1)` (`200ms–300ms`).
- **Micro-Interactions:**
  - **Cards (`.admin-stat-card`, `.teacher-stat-card`, `.career-compass-card`, `.academic-option`):** `transform: translateY(-2px)` + deeper shadow on `:hover`.
  - **Primary Action Buttons (`.btn-primary`, `.btn-admin-add-user`, `.career-compass-cta`):** `transform: translateY(-1px)` + expanded blue glow shadow on `:hover`; `translateY(0)` or `scale(0.99)` on `:active`.
  - **Contextual Arrow Nudge:** `.academic-option:hover::after` translates `2px`; `.career-compass-cta:hover .career-compass-cta-arrow` translates `(2px, -2px)`.
  - **Focus States:** Form inputs shift background `#F8FAFC → #FFFFFF`, border `#3B82F6`/`#2563EB`, ring `0 0 0 3px rgba(59,130,246,0.15)`; `academics.css` applies `:focus-visible` `2px solid #2563EB` (`outline-offset: 2px`).
- **Keyframe Catalog:**
  - `spin` (button & modal spinners)
  - `fadeIn` (auth notices & batch modal, `-4px` vertical slide-in)
  - `menuDrop` (user action dropdown)
  - `modalOverlayFadeIn` / `modalContentZoomIn` / `adminModalFadeIn` (backdrop opacity + `scale(0.96–0.97) translateY(8px)` entry)
  - `profileFadeIn` (`4px` page fade-in)
  - `accordionDown` (`Teacher` student report expansion)
  - `pulse-dot` (live SMTP connected green dot pulse)

---

## 7. Responsive Design Rules

| Breakpoint | Targets Affected | Layout Adjustments |
|---|---|---|
| `max-width: 1080px` | Email Reports (`portal.css:8686, 9932`) | Multi-column report grids collapse |
| `max-width: 1024px` | Side-by-side Report Comparison & Score Views (`portal.css:4759, 6499`) | Split report panes stack vertically |
| `max-width: 960px` | Week 1–12 Teacher Dashboard (`portal.css:3349`) | Dense table toolbar/filter controls wrap |
| `max-width: 900px` | Academics Workspace & OCR Viewer (`academics.css:1197`, `portal.css:3903`) | `.student-lab-workspace` switches from `2-col` sidebar+detail to `1fr` stacked |
| `max-width: 860px` | Admin Toolbar & Profile Grid (`portal.css:5530, 7194`) | `.admin-header-row` stacks column-wise; `.profile-dashboard-grid` becomes `1fr` |
| `max-width: 820px` | Academics Grids (`academics.css:1203`) | `.academic-branches` & `.academic-summary` drop from 3–4 cols to `2` cols |
| `max-width: 768px` | Portal Form Grid, Teacher Filters, Admin Filters, Pagination (`portal.css:272, 1904, 3066`) | 5-col form becomes `1fr`; `.admin-filters-bar` & `.pagination-bar` stack vertically |
| `max-width: 640px` | Cards, Career Compass, Profile Header, File Slots, Modals (`portal.css:7201, 10899`, `academics.css:1210`, `student-roster.css:218`) | Side padding drops to `1rem`; `.student-file-slots.two-col` & `.career-compass-metrics-grid` stack `1fr`; `.academic-tabs` becomes full width |
| `max-width: 520px` | Academics & Roster Mobile (`academics.css:1232`, `student-roster.css:235`) | `.academic-summary` & `.academic-branches` drop to `1fr`; button rows expand `width: 100%` |

---

## 8. Reusable Components Inventory

| Component | Path | Purpose & Visual Role |
|---|---|---|
| `Navbar` / `Sidebar` | `frontend/src/components/Navbar.jsx`, `frontend/src/components/Sidebar.jsx` | Sticky translucent top header bar (`#FFFFFF` 92% + blur) + `310px` left slide-out role navigation drawer |
| `ProfileAvatar` | `frontend/src/components/ProfileAvatar.jsx` | Initials badge + async progressive photo overlay (`.profile-avatar`) |
| `AuthLayout` | `frontend/src/components/AuthLayout.jsx` | Centered `440px` gateway shell with `AP` gradient monogram card |
| `InputField` | `frontend/src/components/InputField.jsx` | Controlled labeled input with required asterisk, validation error state, and helper text |
| `GoogleButton` | `frontend/src/components/GoogleButton.jsx` | Standard OAuth button (`.btn-google`) with embedded 4-color Google SVG mark |
| `FileUploadZone` | `frontend/src/components/FileUploadZone.jsx` | Dashed `.c`/`.pdf` drag-and-drop zone with file badges and removable file list chips |
| `AdminStatCard` | `frontend/src/components/admin/AdminStatCard.jsx` | Metric card with `3px` colored top bar, tinted icon tile, optional interactive filter state (`clickable`) |
| `Pagination` | `frontend/src/components/admin/Pagination.jsx` | Windowed numeric pagination footer bar (`.pagination-bar`) |
| `RoleBadge` & `StatusBadge` | `frontend/src/components/admin/RoleBadge.jsx`, `frontend/src/components/admin/StatusBadge.jsx` | Semantic role tags (`.role-badge`) and dot-prefixed account status pills (`.status-badge-pill`) |
| `UserActionsMenu` | `frontend/src/components/admin/UserActionsMenu.jsx` | `32px` kebab trigger (`⋮`) opening `200px` animated dropdown with role dots and danger toggle |
| `AcademicUI` (`AcademicLayout`, `Panel`, `Resource`, `Notice`, `Field`, `AcademicTable`, `Status`, `DownloadButton`) | `frontend/src/components/academics/AcademicUI.jsx` | Shared layout wrapper, accented panel cards, standardized table, status pills, and download buttons for Academics module |
| `AcademicTracker` (`SubmissionHistory`), `LabAssignments`, `StudentExcelImport` | `frontend/src/components/academics/*` | Collapsible revision history accordions, lab checklist assignment cards, and Excel roster preview table |
| Teacher Viewer Modules (`TeacherStats`, `ReportFilters`, `StudentScoreTable`, `StudentReportCard`, `WeekReportCard`, `EmailReportModal`, `MarkdownReportRenderer`, `UploadedPdfViewer`, `ExtractedTextViewer`) | `frontend/src/components/teacher/*` | Modular evaluation grid, filters, PDF canvas modal viewer, KaTeX-enabled report renderer, and email dispatch modal |

---

## 9. Observed Design Inconsistencies (In Existing Code)

1. **Global `.btn-primary` and `.btn-secondary` Cascade Collisions:**
   - `auth.css` (`148–163`) sets `.btn-primary { width: 100%; margin-top: 0.5rem; border-radius: 6px; }`.
   - `portal.css` redefines `.btn-primary` **twice** (`line 539` with linear gradient + `8px` radius, and `line 10158` with solid `#2563EB` + `0.6rem 1.25rem` padding), without resetting `width: 100%; margin-top: 0.5rem;` from `auth.css`.
   - Because all three load globally in `App.jsx`, non-auth buttons (`.career-compass-admin-actions .btn-primary`, `.academics :is(.btn-secondary, .btn-admin-add-user)`) require local `width: auto; margin: 0;` overrides.
2. **Duplicate Modal Definitions in `portal.css`:**
   - `.portal-modal-backdrop`, `.confirmation-modal-card`, `.progress-modal-card`, and `.history-detail-modal-card` are defined at both `portal.css:9405–9451` (`z-index: 9999`, `border-radius: 12px`, `max-width: 520px`) and `portal.css:10233–10282` (`z-index: 1000`, `border-radius: 14px`, `max-width: 540px`). The later rule wins for `z-index`, lowering it from `9999` to `1000` (same layer as `.sidebar-backdrop`).
3. **Unstyled Toast Class in `EmailReportsPage.jsx`:**
   - `EmailReportsPage.jsx:536` renders `<div className="portal-toast toast-...">`, but `.portal-toast` has **no CSS rules** in any stylesheet (`index.css`, `portal.css`, `auth.css`, etc.), whereas other pages use `.alert-message` or `.profile-alert`.
4. **Class Name Mismatch in `LoginPage.jsx`:**
   - `LoginPage.jsx:23` renders `<div className="alert alert-error">`; `auth.css:271` styles `.alert-error` directly without needing `.alert`. It functions visually via `.alert-error`, while portal pages use `.alert-message.error` (`portal.css:744`).
5. **Divergent Role Pill Color Palettes:**
   - Sidebar (`portal.css:178-188`) styles `TEACHER` in pink (`#FDF2F8` / `#DB2777`), while `RoleBadge` (`portal.css:2783-2787`) styles `TEACHER` in green (`#F0FDF4` / `#15803D`).
6. **Mixed Modal Mechanisms & Iconography:**
   - Most portals use custom fixed-overlay `<div>` modals (`admin-modal-overlay`, `portal-modal-backdrop`), whereas `StudentRosterPage.jsx` uses a native `<dialog className="roster-dialog">` with `::backdrop` (`blur(2px)` instead of `blur(4px–5px)`).
   - Navigation and toolbars mix crisp `2px`-stroke inline SVGs with system emojis (`⚠️`, `✅`, `⏳`, `👥`, `🎓`, `📦`, `📁`) across alerts, empty states, and stat cards.
7. **Unused Dark Background Variables & Font Weight `800` Gap:**
   - `index.css:15-16` defines `--color-bg: #0F172A` and `--color-bg-subtle: #1E293B` under `:root`, but the app is strictly light-themed (`#F1F5F9` / `#F8FAFC` / `#FFFFFF`).
   - `index.html:14` loads `Inter:wght@400;500;600;700` while CSS declares `font-weight: 800` on multiple page titles and KPI values.

---

## 10. Concise Master Design Specification (Reusable Reference)

Use the following canonical tokens and layout patterns when building or unifying pages in AuthPortal:

| Specification | Canonical Standard |
|---|---|
| **Canvas & Atmosphere** | `#F8FAFC` base (`#F1F5F9` body) with soft top-left blue (`rgba(59,130,246,0.05)`) and bottom-right indigo (`rgba(99,102,241,0.05)`) radial washes; sticky translucent top bar (`rgba(255,255,255,0.92)` + `blur(12px)`) |
| **Typography** | `'Inter', system-ui, sans-serif`; Page H1 `1.75rem–1.85rem` (`700–800`, `-0.02em`); Card H2/H3 `1.125rem–1.25rem` (`700`); Body `0.875rem–0.95rem` (`#0F172A` primary, `#64748B` muted); Labels `0.825rem–0.85rem` (`600`); Table heads `0.75rem` uppercase `700` |
| **Container Shell** | `.portal-layout` → `<Navbar />` → `main.portal-container` (`max-width: 1200px`, `1440px` for dense grids; padding `2rem 1.5rem 4rem`) |
| **Surface Cards & Panels** | `#FFFFFF` fill, `1px solid #E2E8F0` border, `14px` radius (`12px` for metric/sub-cards), `1px–4px` subtle slate shadow; optional `3px` top linear blue/indigo accent bar (`#3B82F6 → #6366F1`) |
| **Buttons** | `38px` height (`0 0.95rem–1.25rem` padding), `8px` radius, `600` weight, `inline-flex`, `white-space: nowrap`, explicit `width: auto; margin: 0` when using `.btn-primary` outside `.auth-form`; Primary `#2563EB` / `#3B82F6→#2563EB` gradient; Secondary `#FFFFFF` with `1px solid #CBD5E1` |
| **Inputs & Selects** | `#F8FAFC` fill (white inside modals/profile), `1px solid #CBD5E1`, `8px` radius, `0.6rem–0.65rem 0.85rem` padding; focus transitions to `#FFFFFF` fill + `#3B82F6` border + `0 0 0 3px rgba(59,130,246,0.15)` |
| **Tables & Filters** | Grouped inside `.admin-card-container` / `.academic-panel` (`14px` radius, `overflow: hidden`); `#FAFAFA` filter strip above `overflow-x: auto` table; `#F8FAFC` header; `#F1F5F9` row dividers; `#FAFAFA` `.pagination-bar` footer |
| **Status Indicators** | Pill tags (`9999px` radius, `0.75rem`, `700` weight, `1px` border): Green (`#DCFCE7`/`#BBF7D0`/`#15803D`), Blue (`#EFF6FF`/`#BFDBFE`/`#1D4ED8`), Amber (`#FEF3C7`/`#FDE68A`/`#B45309`), Red (`#FEE2E2`/`#FECACA`/`#B91C1C`) |
| **Modals & Drawers** | Fixed full-screen overlay `rgba(15,23,42,0.6)` + `backdrop-filter: blur(4px–5px)`, white `14px` card (`max-width: 480px–540px`), `#F8FAFC` header/footer dividers, `200ms–250ms` cubic-bezier fade/scale entrance |
| **Breakpoints** | Collapse multi-column workspaces at `900px` / `860px`; collapse filters/toolbars/pagination at `768px`; adjust card padding & single-column metrics at `640px` / `520px` |

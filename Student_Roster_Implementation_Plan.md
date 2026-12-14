# AuthPortal student roster implementation plan

## 1. Admin roster

The admin sidebar and Admin Console open the Students page at `/admin/students`. Use the shared portal header, buttons, table, and pagination. Admins can search by name or ID, filter by branch, class, section, and registration status, and add or update individual records.

Store academic details in `student_roster`, with a unique institutional email and immutable student ID. The admin API exposes paginated reads, creation, and version-checked updates. The directory reports **Registered** when a student-role account exists with the same email. Account status and email verification are separate from this directory indicator.

## 2. Bulk import

1. Inspect the supplied `studentslist.zip` to establish its file types, column names, and the source of branch, class, section, and institutional email. Confirm any campus/domain mappings that the source leaves implicit.
2. Add an **Import students** action to the roster. Stage and validate rows server-side, then preview additions, updates, and rejected rows with their source locations. Keep the student roster import independent of the existing evaluation-report JSON uploads.
3. Require admin confirmation before applying a valid import. Upsert by normalized student ID, reject conflicting emails, and keep existing students omitted from the upload. Use a transaction and version checks so imports can be retried without duplicates and cannot overwrite a newer manual edit.

## 3. Registration autofill

1. Resolve a roster match on the backend by exact normalized institutional email after proof of ownership. Check Google/OIDC's verified email claim and add email verification to password registration before using roster details there.
2. Link the verified student account to the stable student ID and expose roster-backed name, branch, class, and section in the authenticated profile. Read those fields from the roster so an admin correction becomes available without copying data across tables.
3. Preserve the existing onboarding flow for unmatched students and report unmatched accounts for admin review. Backfill existing accounts only where ownership and matching email can be established. Keep public registration responses independent of whether an email has a roster record.

## 4. Faculty assignment by section and lab

1. Model stable sections by academic term, branch, class, and section. Give each lab a stable identifier and record an offering for each section, lab, and term. Keep term-specific enrolments so moving a student next term preserves historical results.
2. Add a **Faculty assignments** admin view with term, section, lab, and teacher selectors. Store assignments against the offering and teacher account. A teacher can serve multiple offerings, and a section can have different teachers per lab.
3. Scope teacher roster, submissions, grades, and downloads on the backend to assigned offerings. Migrate existing submission and evaluation records to an explicit offering before enabling this restriction in production.

## Release checks

| Area | Acceptance checks |
| --- | --- |
| Admin roster | Add, edit, search, filter, paginate, reject duplicates, reject stale edits, and deny access to students and teachers. |
| Import | Preview invalid and duplicate rows, import the same file twice without duplicating students, and verify rollback on conflicts. |
| Registration | Test verified matches, unmatched accounts, unverified email, the same ID at another domain, and an admin correction after registration. |
| Faculty | Assign separate labs to different teachers in one section, verify the term boundary, and check that direct API requests cannot see other offerings. |

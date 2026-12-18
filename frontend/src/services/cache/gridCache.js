/**
 * In-memory cache for the teacher observation evaluations grid, scoped by semester.
 * Enables instant tab and semester switching with Stale-While-Revalidate behavior.
 */
class GridCache {
  constructor() {
    this.entries = new Map();
  }

  _key(semester = null) {
    return semester != null ? String(semester) : 'default';
  }

  get(semester = null) {
    return this.entries.get(this._key(semester))?.data ?? null;
  }

  set(semesterOrData, maybeData) {
    let key = 'default';
    let gridData = semesterOrData;
    if (maybeData !== undefined) {
      key = this._key(semesterOrData);
      gridData = maybeData;
    }
    this.entries.set(key, {
      data: gridData,
      timestamp: Date.now(),
    });
  }

  has(semester = null) {
    return this.entries.has(this._key(semester));
  }

  invalidate(semester = null) {
    if (semester != null) {
      this.entries.delete(this._key(semester));
    } else {
      this.entries.clear();
    }
  }
}

export const gridCache = new GridCache();

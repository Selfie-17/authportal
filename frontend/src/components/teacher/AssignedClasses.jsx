import React from 'react';
import { Link } from 'react-router-dom';
import { ACADEMIC_API } from '../../services/academicsService';
import { Resource, currentTerm, formatSectionLabel, sessionLabel, useAcademicResource } from '../academics/AcademicUI';

const termKey = (lab) => `${lab.sessionYear}/${lab.semester}`;

/** Lists of labs that belong together, in the order of the server. */
function groups(labs, keyOf) {
  const found = new Map();
  labs.forEach((lab) => found.set(keyOf(lab), [...(found.get(keyOf(lab)) || []), lab]));
  return [...found.values()];
}
const subjectsOf = (labs) => groups(labs, (lab) => lab.courseId);

function Term({ labs }) {
  return <div className="assigned-subjects">{subjectsOf(labs).map((classes) => (
    <section key={classes[0].courseId} className="assigned-subject">
      <h4>{classes[0].name}</h4>
      <ul>{classes.map((lab) => <li key={lab.id}>
        <Link to={`/teacher/labs/${lab.id}`}>
          <strong>{[lab.branch, lab.year, formatSectionLabel(lab.section, lab.branch)].filter(Boolean).join(' • ')}</strong>
          <span>{lab.weekCount ? `${lab.publishedCount} of ${lab.weekCount} weeks published` : 'No weeks yet'}</span>
        </Link>
      </li>)}</ul>
    </section>
  ))}</div>;
}

/** The classes and subjects that an administrator has given to this teacher. They cannot be changed here. */
export default function AssignedClasses() {
  const result = useAcademicResource(`${ACADEMIC_API}/faculty/labs`);
  return <section className="profile-dash-card assigned-classes" aria-label="My classes and subjects">
    <div className="profile-card-header">
      <h3 className="profile-card-title">My Classes &amp; Subjects</h3>
    </div>
    <Resource result={result} loadingText="Loading your classes…">{(labs) => {
      const now = currentTerm();
      const present = labs.filter((lab) => termKey(lab) === `${now.year}/${now.semester}`);
      const others = groups(labs.filter((lab) => !present.includes(lab)), termKey);
      return <>
        <p className="assigned-summary">
          {sessionLabel(now.year)} · Semester {now.semester}: {present.length
            ? `${subjectsOf(present).length} ${subjectsOf(present).length === 1 ? 'subject' : 'subjects'}, ${present.length} ${present.length === 1 ? 'class' : 'classes'}`
            : 'no classes are assigned to you'}. An administrator assigns the classes.
        </p>
        {present.length > 0 && <Term labs={present} />}
        {others.map((terms) => <details key={termKey(terms[0])} className="assigned-other">
          <summary>{sessionLabel(terms[0].sessionYear)} · Semester {terms[0].semester} ({terms.length} {terms.length === 1 ? 'class' : 'classes'})</summary>
          <Term labs={terms} />
        </details>)}
      </>;
    }}</Resource>
  </section>;
}

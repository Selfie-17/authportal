export const MODULE_NAMES = {
  ACCOUNTS: 'Accounts', SUBMISSIONS: 'Submissions', MARKS: 'Marks', FEEDBACK: 'Feedback',
  AI_EVALUATION: 'AI evaluation', EMAIL: 'Email', LABS: 'Labs and weeks',
};

/** "LAB_REVIEW_SAVED" or "TeacherEvaluation" as words. */
const words = (code) => {
  const text = code.replace(/([a-z])([A-Z])/g, '$1 $2').replace(/_/g, ' ').toLowerCase();
  return (text.charAt(0).toUpperCase() + text.slice(1)).replace(/\b(ai|zip|json)\b/gi, (part) => part.toUpperCase());
};

export const actionName = words;

/** The person is known by name; a deleted account leaves only its number. */
export const actorName = ({ actorId, actorName: name }) => name || (actorId == null ? 'System' : `Former account ${actorId}`);

export const targetName = ({ targetType, targetId }) => [words(targetType), targetId?.replace(/[{}]/g, '').replace(/=/g, ' ')].filter(Boolean).join(' ');

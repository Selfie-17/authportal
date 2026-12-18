import React, { useEffect, useState } from 'react';
import { selfLearningService } from '../../services/selfLearningService';

const SENSITIVE_RE = /(ghp_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|\b\d{10}\b|[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,})/;

export default function LessonAiTutor({
  courseName,
  courseLang,
  topicTitle,
  language,
  currentPart,
  externalPrompt = '',
  externalPromptVersion = 0,
}) {
  const [open, setOpen] = useState(false);
  const [input, setInput] = useState('');
  const [messages, setMessages] = useState([]);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState('');

  const isTe = language === 'te';

  useEffect(() => {
    if (externalPromptVersion > 0 && externalPrompt) {
      setOpen(true);
      sendQuestion(externalPrompt);
    }
  }, [externalPromptVersion]);

  const suggestedPrompts = isTe
    ? [
        { label: 'సులభంగా వివరించండి', prompt: 'ఈ భాగాన్ని ఇంకా సులభంగా వివరించండి' },
        { label: 'మరో ఉదాహరణ', prompt: 'ఈ కాన్సెప్ట్‌కు మరో చిన్న ఉదాహరణ ఇవ్వండి' },
        { label: 'క్విజ్ అడగండి', prompt: 'ఈ పాఠంపై నన్ను ఒక చిన్న ప్రశ్న అడగండి' },
        { label: 'ఇది ఎందుకు ముఖ్యం?', prompt: 'ఇది ప్రోగ్రామింగ్‌లో మరియు ఇంటర్వ్యూలలో ఎందుకు ముఖ్యం?' },
      ]
    : [
        { label: 'Explain simpler', prompt: 'Explain this part in simpler words' },
        { label: 'Another example', prompt: 'Give me another small example for this concept' },
        { label: 'Quiz me', prompt: 'Ask me one short quiz question on this lesson part' },
        { label: 'Why it matters', prompt: 'Why does this concept matter in programming and interviews?' },
      ];

  const sendQuestion = async (text) => {
    const q = (text ?? input).trim();
    if (!q || busy) return;
    if (SENSITIVE_RE.test(q)) {
      setNotice(
        isTe
          ? 'దయచేసి ఫోన్ నంబర్, ఇమెయిల్ లేదా టోకెన్ ఇక్కడ పంపకండి.'
          : 'For your privacy, do not paste phone numbers, emails, or tokens here.',
      );
      return;
    }

    setNotice('');
    setMessages((prev) => [...prev, { role: 'user', content: q }]);
    setInput('');
    setBusy(true);

    try {
      const resp = await selfLearningService.askTutor({
        courseName,
        courseLang,
        topicTitle,
        language,
        currentPart: (currentPart || '').slice(0, 6000),
        question: q,
        history: messages.slice(-6),
      });
      setMessages((prev) => [...prev, { role: 'assistant', content: resp.reply }]);
    } catch (err) {
      setMessages((prev) => [
        ...prev,
        {
          role: 'assistant',
          content: isTe
            ? 'ప్రస్తుతం సమాధానం రాలేదు. కాసేపటి తర్వాత మళ్ళీ ప్రయత్నించండి.'
            : (err.message || 'Could not reach the AI Tutor. Please try again.'),
        },
      ]);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="sl-tutor-floating">
      {open && (
        <div className="sl-tutor-window" role="dialog" aria-label={isTe ? 'Tutor ని అడగండి' : 'Ask the tutor'}>
          <div className="sl-tutor-head">
            <div>
              <strong>{isTe ? 'Tutor ని అడగండి' : 'Ask the tutor'}</strong>
              <div className="sl-tutor-topic">
                {courseName}{topicTitle ? ` · ${topicTitle}` : ''}
              </div>
            </div>
            <div className="sl-tutor-head-actions">
              <button
                type="button"
                className="sl-tutor-head-btn"
                onClick={() => { setMessages([]); setNotice(''); }}
                title="New chat"
              >
                New chat
              </button>
              <button
                type="button"
                className="sl-tutor-head-btn"
                onClick={() => setOpen(false)}
                aria-label="Close"
                title="Close"
              >
                ×
              </button>
            </div>
          </div>

          <div className="sl-tutor-messages">
            {messages.length === 0 ? (
              <div className="sl-tutor-welcome">
                <p>
                  {isTe
                    ? 'ఈ topic గురించి మీకు ఏ సందేహమైనా అడగండి.'
                    : 'Ask anything about the current topic or try a quick prompt:'}
                </p>
                <div className="sl-tutor-chips">
                  {suggestedPrompts.map((item) => (
                    <button
                      key={item.label}
                      type="button"
                      className="sl-tutor-chip"
                      onClick={() => sendQuestion(item.prompt)}
                    >
                      {item.label}
                    </button>
                  ))}
                </div>
              </div>
            ) : (
              messages.map((m, idx) => (
                <div key={idx} className={`sl-tutor-msg ${m.role === 'user' ? 'user' : 'bot'}`}>
                  {m.content}
                </div>
              ))
            )}
            {busy && (
              <div className="sl-tutor-msg bot">
                {isTe ? 'ఆలోచిస్తోంది…' : 'Thinking…'}
              </div>
            )}
          </div>

          {notice && <div className="sl-tutor-notice">{notice}</div>}

          <form
            className="sl-tutor-form"
            onSubmit={(e) => {
              e.preventDefault();
              sendQuestion();
            }}
          >
            <input
              type="text"
              className="sl-tutor-input"
              placeholder={isTe ? 'మీ ప్రశ్న రాయండి...' : 'Ask a question...'}
              value={input}
              onChange={(e) => setInput(e.target.value)}
              disabled={busy}
            />
            <button type="submit" className="sl-tutor-send" disabled={busy || !input.trim()}>
              {isTe ? 'పంపు' : 'Send'}
            </button>
          </form>
        </div>
      )}

      <button
        type="button"
        className="sl-tutor-bubble"
        onClick={() => setOpen((prev) => !prev)}
        aria-label={open ? 'Close tutor' : 'Ask the tutor'}
      >
        <span>{isTe ? 'Tutor ని అడగండి' : 'Ask the tutor'}</span>
      </button>
    </div>
  );
}

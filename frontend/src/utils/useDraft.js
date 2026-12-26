import { useState } from 'react';
import { unsaved } from './unsaved';

const same = (a, b) => JSON.stringify(a) === JSON.stringify(b);

/** Form values that survive a reload of the list or a visit to another page until they are saved or discarded. */
export function useDraft(key, initial) {
  const [start] = useState(initial);
  const [value, setValue] = useState(() => unsaved.get(key) ?? start);
  const change = (update) => {
    const next = { ...value, ...update };
    setValue(next);
    if (same(next, start)) unsaved.drop(key);
    else unsaved.keep(key, next);
  };
  const discard = () => {
    unsaved.drop(key);
    setValue(start);
  };
  return { value, change, discard, dirty: !same(value, start) };
}

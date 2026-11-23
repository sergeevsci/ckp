import { useLayoutEffect, useRef } from 'react';

const guards = new Map<() => boolean, string>();

export function confirmNavigation() {
  const dirty = [...guards].filter(([isDirty]) => isDirty()).map(([, label]) => label);
  return !dirty.length || window.confirm(`Есть несохранённые изменения или незавершённый запрос (${dirty.join(', ')}). Покинуть форму и потерять изменения?`);
}

export function useUnsavedChanges(dirty: boolean, label = 'форма') {
  const current = useRef(dirty);
  const guard = useRef<() => boolean>(null);
  if (!guard.current) guard.current = () => current.current;
  current.current = dirty;
  // A navigation click can immediately follow a successful save that unmounts
  // the editor. Layout cleanup removes its global guard during that commit,
  // before the next user event can observe a stale dirty form.
  useLayoutEffect(() => {
    const isDirty = guard.current!;
    guards.set(isDirty, label);
    const unload = (event: BeforeUnloadEvent) => {
      if (current.current) { event.preventDefault(); event.returnValue = ''; }
    };
    window.addEventListener('beforeunload', unload);
    return () => { guards.delete(isDirty); window.removeEventListener('beforeunload', unload); };
  }, [label]);
  return () => {
    current.current = false;
    guards.delete(guard.current!);
  };
}

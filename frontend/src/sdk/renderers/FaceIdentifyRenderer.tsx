import { useState } from 'react';
import type { RendererProps } from '.';
import { Hint } from './MultipleChoiceRenderer';
import { useShortcuts } from './useShortcuts';

interface Candidate { id: string | number; name: string }

const DEFAULT_EXTRA = ['different_people', 'not_a_face'];
const MAX_NAME = 200;

const label = (c: string) => {
  const s = c.replace(/_/g, ' ');
  return s.charAt(0).toUpperCase() + s.slice(1);
};

/**
 * "Who is this?" — a grid of face images (loaded by the worker's browser from the caller's URLs), an optional
 * context image, one button per per-item candidate (keys 1-8), a box for a new name, extra choices and Skip.
 * Answers: {candidateId} | {newName} | {choice} | {skip: true}.
 */
export function FaceIdentifyRenderer({ config, payload, value, onChange, focused = true, onAnswered, readOnly }: RendererProps) {
  const images: string[] = Array.isArray(payload?.images) ? payload.images : [];
  const candidates: Candidate[] = Array.isArray(payload?.candidates) ? payload.candidates.slice(0, 8) : [];
  const allowNewName = config?.allowNewName !== false;
  const extras: string[] = Array.isArray(config?.extraChoices) ? config.extraChoices : DEFAULT_EXTRA;

  const [failed, setFailed] = useState<Set<string>>(new Set());
  const [name, setName] = useState<string>(typeof value?.newName === 'string' ? value.newName : '');
  const fail = (key: string) => setFailed(prev => new Set(prev).add(key));

  const answer = (a: any) => {
    if (readOnly) return;
    onChange(a);
    onAnswered?.();
  };
  const pickCandidate = (c: Candidate) => { setName(''); answer({ candidateId: c.id }); };

  const shortcuts: Record<string, () => void> = {};
  candidates.forEach((c, i) => { shortcuts[String(i + 1)] = () => pickCandidate(c); });
  useShortcuts(shortcuts, focused && !readOnly);

  const typeName = (text: string) => {
    if (readOnly) return;
    const t = text.slice(0, MAX_NAME);
    setName(t);
    const trimmed = t.trim();
    onChange(trimmed ? { newName: trimmed } : undefined);
  };

  const selectedCandidate = value?.candidateId !== undefined ? String(value.candidateId) : null;
  const selectedChoice: string | null = value?.choice ?? null;
  const skipped = value?.skip === true;
  const btn = (on: boolean) =>
    'min-h-[44px] w-full px-3 py-2 rounded border text-sm text-left flex items-center gap-2 disabled:opacity-60 ' +
    (on ? 'bg-amber-500 text-slate-900 border-amber-600' : 'bg-white hover:bg-slate-100');

  const brokenCount = failed.size;

  return (
    <div className="space-y-4" data-testid="face-identify">
      {payload?.caption && <div className="text-sm text-slate-600">{payload.caption}</div>}

      <div className="grid grid-cols-2 sm:grid-cols-3 md:grid-cols-4 gap-2" aria-label="Face images">
        {images.map((src, i) => {
          const key = `f${i}`;
          return failed.has(key) ? (
            <div key={key} role="alert"
                 className="aspect-square rounded border border-rose-200 bg-rose-50 text-rose-800 text-xs p-2 flex items-center justify-center text-center">
              Couldn't load image {i + 1}. Its link may have expired — reload the page.
            </div>
          ) : (
            <img key={key} src={src} alt={`Face ${i + 1}`} loading="lazy" onError={() => fail(key)}
                 className="aspect-square w-full object-cover rounded border bg-slate-100" />
          );
        })}
      </div>

      {payload?.contextImage && (
        <div>
          <div className="text-[11px] uppercase tracking-wider text-slate-500 mb-1">Context</div>
          {failed.has('ctx') ? (
            <div role="alert" className="rounded border border-rose-200 bg-rose-50 text-rose-800 text-xs p-2">
              Couldn't load the context image. Its link may have expired — reload the page.
            </div>
          ) : (
            <img src={payload.contextImage} alt="Context" loading="lazy" onError={() => fail('ctx')}
                 className="max-h-40 max-w-full rounded border bg-slate-100" />
          )}
        </div>
      )}
      {brokenCount > 0 && <div className="sr-only">{brokenCount} image(s) failed to load</div>}

      <div className="text-sm font-medium text-slate-800">Who is this?</div>

      {candidates.length > 0 && (
        <div className="grid grid-cols-1 sm:grid-cols-2 gap-2">
          {candidates.map((c, i) => (
            <button key={String(c.id)} type="button" disabled={readOnly} onClick={() => pickCandidate(c)}
                    aria-pressed={selectedCandidate === String(c.id)}
                    className={btn(selectedCandidate === String(c.id))}>
              <kbd className="text-[10px] bg-slate-100 text-slate-600 border border-slate-200 rounded px-1">{i + 1}</kbd>
              <span className="truncate">{c.name}</span>
            </button>
          ))}
        </div>
      )}

      {allowNewName && (
        <label className="block text-sm">
          <span className="text-slate-700">Someone else? Type their name</span>
          <input type="text" value={name} maxLength={MAX_NAME} readOnly={readOnly} placeholder="Full name"
                 onChange={e => typeName(e.target.value)}
                 onKeyDown={e => { if (e.key === 'Enter' && name.trim()) { e.preventDefault(); onAnswered?.(); } }}
                 className="mt-1 w-full min-h-[44px] rounded border border-slate-300 p-2 text-base" />
        </label>
      )}

      <div className="grid grid-cols-1 sm:grid-cols-3 gap-2">
        {extras.map(c => (
          <button key={c} type="button" disabled={readOnly} onClick={() => { setName(''); answer({ choice: c }); }}
                  aria-pressed={selectedChoice === c} className={btn(selectedChoice === c)}>
            {label(c)}
          </button>
        ))}
        <button type="button" disabled={readOnly} onClick={() => { setName(''); answer({ skip: true }); }}
                aria-pressed={skipped} className={btn(skipped)}>
          Skip
        </button>
      </div>

      {candidates.length > 0 && !readOnly && (
        <Hint>Press <kbd className="kbd">1</kbd>{candidates.length > 1 ? <>–<kbd className="kbd">{candidates.length}</kbd></> : null} to pick a candidate.</Hint>
      )}
    </div>
  );
}

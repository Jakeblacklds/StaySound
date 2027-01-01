import { useEffect, useRef, useState, type ReactNode } from 'react';
import { useSlidingThumb } from '../../../motion/useSlidingThumb';
import { StayIcon } from '../../../icons/StayIcon';

export type LibrarySort = 'recent' | 'az' | 'artist';

const SORT_LABELS: Record<LibrarySort, string> = { recent: 'Recientes', az: 'A–Z', artist: 'Artista' };

export function countSongs(count: number): string {
  return `${count} ${count === 1 ? 'canción' : 'canciones'}`;
}

export function totalTime(milliseconds: number): string {
  const minutes = Math.round(milliseconds / 60000);
  return minutes < 60 ? `${minutes} min` : `${Math.floor(minutes / 60)} h ${minutes % 60} min`;
}

export function LibraryTitle({ title, stats }: { title: ReactNode; stats?: string }) {
  return (
    <header className="lib-head">
      <h1>{title}</h1>
      {stats ? <p>{stats}</p> : null}
    </header>
  );
}

interface LibraryToolbarProps {
  /** Shown in the bar once the page heading has scrolled away. */
  title?: string;
  onPlay?: () => void;
  onShuffle?: () => void;
  sorts?: LibrarySort[];
  sort?: LibrarySort;
  onSort?: (sort: LibrarySort) => void;
  query: string;
  onQuery: (query: string) => void;
  children?: ReactNode;
}

/** Stays at the top while the list scrolls under it. ⌘F reaches the search from anywhere. */
export function LibraryToolbar({ title, onPlay, onShuffle, sorts, sort, onSort, query, onQuery, children }: LibraryToolbarProps) {
  const [searchFocused, setSearchFocused] = useState(false);
  const searchRef = useRef<HTMLInputElement>(null);
  const sentinelRef = useRef<HTMLDivElement>(null);
  const [stuck, setStuck] = useState(false);
  const sortRef = useSlidingThumb<HTMLDivElement>(':scope > .on', sort);

  // Clear until the list scrolls under it; a solid band over the open page reads as a box.
  useEffect(() => {
    const sentinel = sentinelRef.current;
    if (!sentinel) return;
    const observer = new IntersectionObserver(
      ([entry]) => setStuck(!entry.isIntersecting),
      { root: sentinel.closest('.circ-content') },
    );
    observer.observe(sentinel);
    return () => observer.disconnect();
  }, []);

  useEffect(() => {
    const focusSearch = (event: KeyboardEvent) => {
      if (!(event.metaKey || event.ctrlKey) || event.key.toLowerCase() !== 'f') return;
      event.preventDefault();
      searchRef.current?.focus();
      searchRef.current?.select();
    };
    window.addEventListener('keydown', focusSearch);
    return () => window.removeEventListener('keydown', focusSearch);
  }, []);

  return (
    <>
      <div ref={sentinelRef} className="lib-toolbar-sentinel" aria-hidden="true" />
      <div className={`lib-toolbar ${stuck ? 'stuck' : ''}`}>
        {title ? <strong className="lib-toolbar-title" aria-hidden={!stuck}><span>{title}</span></strong> : null}
        <button type="button" className="lib-play" onClick={onPlay} disabled={!onPlay} aria-label="Reproducir">
          <StayIcon name="play" size={26} />
        </button>
        <button type="button" className="lib-pill" onClick={onShuffle} disabled={!onShuffle}>
          <StayIcon name="shuffle" size={20} />
          <span>Aleatorio</span>
        </button>
        {children}
        {sorts && onSort ? (
          <div className="lib-sort" ref={sortRef} role="group" aria-label="Ordenar">
            <span className="lib-sort-thumb" data-thumb aria-hidden="true" />
            {sorts.map(option => (
              <button key={option} type="button" className={sort === option ? 'on' : ''} aria-pressed={sort === option} onClick={() => onSort(option)}>
                {SORT_LABELS[option]}
              </button>
            ))}
          </div>
        ) : null}
        <label className="lib-search">
          <StayIcon name="tab-search" size={18} state={searchFocused ? 1 : 0} />
          <input
            ref={searchRef}
            onFocus={() => setSearchFocused(true)}
            onBlur={() => setSearchFocused(false)}
            value={query}
            onChange={event => onQuery(event.target.value)}
            onKeyDown={event => { if (event.key === 'Escape') { onQuery(''); event.currentTarget.blur(); } }}
            placeholder="Buscar"
            aria-label="Buscar"
          />
          <kbd aria-hidden="true">⌘F</kbd>
        </label>
      </div>
    </>
  );
}

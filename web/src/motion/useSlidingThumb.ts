import { useLayoutEffect, useRef, type RefObject } from 'react';

/**
 * One highlight that travels between the choices of a control, instead of a background that
 * blinks from one to the next. The container holds a `[data-thumb]` child; the chosen item is
 * whatever matches `selected`. The leading edge moves first and the trailing one follows.
 */
export function useSlidingThumb<T extends HTMLElement>(selected: string, key: unknown): RefObject<T | null> {
  const containerRef = useRef<T | null>(null);
  const last = useRef<{ top: number; left: number } | null>(null);

  useLayoutEffect(() => {
    const container = containerRef.current;
    const thumb = container?.querySelector<HTMLElement>(':scope > [data-thumb]');
    if (!container || !thumb) return;

    const place = () => {
      const target = container.querySelector<HTMLElement>(selected);
      if (!target) {
        thumb.style.opacity = '0';
        last.current = null;
        return;
      }
      const next = {
        top: target.offsetTop,
        left: target.offsetLeft,
      };
      // Appearing from nowhere must not slide in from the corner.
      thumb.dataset.instant = last.current ? '' : 'true';
      thumb.dataset.moving = last.current && next.top < last.current.top ? 'up'
        : last.current && next.left < last.current.left ? 'back' : 'down';
      Object.assign(thumb.style, {
        opacity: '1',
        top: `${next.top}px`,
        bottom: `${container.clientHeight - next.top - target.offsetHeight}px`,
        left: `${next.left}px`,
        right: `${container.clientWidth - next.left - target.offsetWidth}px`,
      });
      last.current = next;
    };

    place();
    // observe() reports once straight away; only a real resize may skip the travel.
    let size = `${container.clientWidth}x${container.clientHeight}`;
    const observer = new ResizeObserver(() => {
      const next = `${container.clientWidth}x${container.clientHeight}`;
      if (next === size) return;
      size = next;
      last.current = null;
      place();
    });
    observer.observe(container);
    return () => observer.disconnect();
  }, [selected, key]);

  return containerRef;
}

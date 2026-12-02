import { useLayoutEffect, useRef, type RefObject } from 'react';
import { MOTION, reduceMotion } from './motionSystem';

/**
 * Keeps keyed children (`data-flip-key`) continuous when the list changes: the ones that
 * stay travel from their old slot to the new one, newcomers grow in where they land. Positions
 * are relative to the container, so scrolling (and virtualisation) never animates anything.
 */
export function useListMotion<T extends HTMLElement>(signature: unknown): RefObject<T | null> {
  const containerRef = useRef<T | null>(null);
  const previous = useRef(new Map<string, { x: number; y: number }>());
  const lastSignature = useRef(signature);

  useLayoutEffect(() => {
    const container = containerRef.current;
    if (!container) return;
    const changed = lastSignature.current !== signature;
    lastSignature.current = signature;
    // Measuring hundreds of tiles on every render costs more than the movement is worth.
    if (container.childElementCount > 120) { previous.current.clear(); return; }
    const base = container.getBoundingClientRect();
    const before = previous.current;
    const next = new Map<string, { x: number; y: number }>();
    const items = Array.from(container.querySelectorAll<HTMLElement>('[data-flip-key]'));
    for (const item of items) {
      // A re-render that changes nothing (the virtual window moving) must not cut a move short.
      if (changed) item.getAnimations().forEach(animation => { if (animation.id === 'flip') animation.cancel(); });
      const box = item.getBoundingClientRect();
      next.set(item.dataset.flipKey!, { x: box.left - base.left, y: box.top - base.top });
    }
    previous.current = next;
    if (!changed || before.size === 0 || reduceMotion()) return;

    for (const item of items) {
      const key = item.dataset.flipKey!;
      const from = before.get(key);
      const to = next.get(key)!;
      if (!from) {
        item.animate(
          [{ opacity: 0, transform: 'scale(.96)' }, { opacity: 1, transform: 'none' }],
          { id: 'flip', duration: 200, easing: MOTION.easeEnter },
        );
        continue;
      }
      const dx = from.x - to.x;
      const dy = from.y - to.y;
      if (Math.abs(dx) < 1 && Math.abs(dy) < 1) continue;
      // A long trip reads as a blur; past a screenful, arrive from the right side only.
      const limit = 520;
      item.animate(
        [{ transform: `translate(${Math.max(-limit, Math.min(limit, dx))}px, ${Math.max(-limit, Math.min(limit, dy))}px)` }, { transform: 'none' }],
        { id: 'flip', duration: 280, easing: MOTION.easeEnter },
      );
    }
  });

  return containerRef;
}

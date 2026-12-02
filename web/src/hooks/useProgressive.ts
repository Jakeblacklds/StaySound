import { useEffect, useRef, useState } from 'react';

/**
 * Mounts a long grid a screenful at a time: the first batch with the page, the rest as the
 * end of it comes near. Hundreds of covers at once is what made opening Álbumes stall.
 */
export function useProgressive(total: number, batch = 36) {
  const [count, setCount] = useState(batch);
  const sentinelRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const sentinel = sentinelRef.current;
    if (!sentinel || count >= total) return;
    const observer = new IntersectionObserver(
      ([entry]) => { if (entry.isIntersecting) setCount(value => value + batch); },
      { root: sentinel.closest('.circ-content'), rootMargin: '900px 0px' },
    );
    observer.observe(sentinel);
    return () => observer.disconnect();
  }, [batch, count, total]);

  return { count: Math.min(count, total), sentinelRef, more: count < total };
}

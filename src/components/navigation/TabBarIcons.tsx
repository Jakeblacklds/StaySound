import React, { memo } from 'react';
import { StaticStayIcon } from '../ui/StaticStayIcon';

export type TabIconName = 'home' | 'library' | 'search' | 'playlists';

type Props = {
  name: TabIconName;
  size: number;
  color: string;
  filled?: boolean;
};

export const TabBarIcon = memo(function TabBarIcon({ name, size, color, filled = false }: Props) {
  return <StaticStayIcon kind={`tab-${name}`} size={size} color={color} state={filled ? 1 : 0} />;
});

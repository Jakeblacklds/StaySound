import React, { memo } from 'react';
import Svg, { Path } from 'react-native-svg';
import { SvgPen, type IconShape } from '../../../web/src/icons/pens';
import { drawStayIcon, stateOf, type StayIconKind } from '../../../web/src/icons/stayIcons';

type Props = {
    kind: StayIconKind;
    size: number;
    color: string;
    state?: 0 | 1;
};

// React Native animates the host view. Reuse the two resting poses across list rows.
const poses = new Map<string, IconShape[]>();

function shapesFor(kind: StayIconKind, state: number) {
    const key = `${kind}/${state}`;
    const cached = poses.get(key);
    if (cached) return cached;
    const pen = new SvgPen();
    drawStayIcon(pen, kind, 0, 1, state);
    poses.set(key, pen.shapes);
    return pen.shapes;
}

export const StaticStayIcon = memo(function StaticStayIcon({ kind, size, color, state = stateOf(kind) }: Props) {
    return (
        <Svg width={size} height={size} viewBox="0 0 24 24" strokeLinecap="round" strokeLinejoin="round">
            {shapesFor(kind, state).map((shape, i) => (
                <Path
                    key={i}
                    d={shape.d}
                    transform={shape.transform}
                    fill={shape.fill === undefined ? 'none' : color}
                    fillOpacity={shape.fill}
                    stroke={shape.stroke === undefined ? 'none' : color}
                    strokeOpacity={shape.stroke}
                    strokeWidth={shape.width}
                />
            ))}
        </Svg>
    );
});

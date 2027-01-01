import React, { memo, useEffect } from 'react';
import { StyleSheet, View } from 'react-native';
import Animated, { useAnimatedStyle, useSharedValue, withSpring } from 'react-native-reanimated';
import { StaticStayIcon } from './StaticStayIcon';

type Props = {
    kind: React.ComponentProps<typeof StaticStayIcon>['kind'];
    size: number;
    active: boolean;
    activeColor: string;
    inactiveColor: string;
};

// Keep both vector poses cached. The UI thread handles the lift and the color transition.
export const ToggleStayIcon = memo(function ToggleStayIcon({ kind, size, active, activeColor, inactiveColor }: Props) {
    const progress = useSharedValue(active ? 1 : 0);
    useEffect(() => {
        progress.value = withSpring(active ? 1 : 0, { damping: active ? 17 : 27, stiffness: 300, mass: 1 });
    }, [active, progress]);

    const off = useAnimatedStyle(() => ({
        opacity: 1 - Math.max(0, Math.min(1, progress.value)),
        transform: [{ scale: 1 - 0.15 * progress.value }],
    }));
    const on = useAnimatedStyle(() => ({
        opacity: Math.max(0, Math.min(1, progress.value)),
        transform: [
            { scale: 0.6 + 0.4 * progress.value },
            { rotate: (kind === 'lyrics' ? 14 * (1 - progress.value) : 0) + 'deg' },
        ],
    }));

    return (
        <View style={{ width: size, height: size }}>
            <Animated.View style={off}>
                <StaticStayIcon kind={kind} size={size} color={inactiveColor} state={0} />
            </Animated.View>
            <Animated.View style={[StyleSheet.absoluteFill, on]}>
                <StaticStayIcon kind={kind} size={size} color={activeColor} state={1} />
            </Animated.View>
        </View>
    );
});

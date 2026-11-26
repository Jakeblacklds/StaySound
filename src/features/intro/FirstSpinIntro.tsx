import React, { useEffect, useState } from 'react';
import { Pressable, StyleSheet, Text, View, useWindowDimensions, type LayoutChangeEvent } from 'react-native';
import Animated, {
    Easing,
    runOnJS,
    useAnimatedProps,
    useAnimatedStyle,
    useSharedValue,
    withTiming,
    type SharedValue,
} from 'react-native-reanimated';
import Svg, { Circle, ClipPath, Defs, G, LinearGradient, Path, Stop } from 'react-native-svg';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { HOME_HEADER } from './homeHeaderGeometry';

/**
 * "Primera vuelta" — the opening the first time StaySound is opened.
 * A dot draws the record, the record fills and spins, sound leaves in rings, the S is cut in
 * on the logo's 40° angle and the name rises letter by letter. Then disc and name fly into
 * Home's brand row while Home appears underneath.
 *
 * Everything reads one shared clock `t`, authored on a 4.4 s grid (the approved preview,
 * docs/previews/intro-animation.html) and played at PACE so it runs in ~2.6 s.
 */

const AUTHORED = 4.4;
const PACE = 0.6;
const WORD = 'StaySound';
const R = 92;
const GROOVES = [40, 48, 56, 64, 71, 78, 85];
const BOX = 2 * (R + 8);           // record canvas (dp)
const MID = BOX / 2;
const RING_BOX = 2 * (R + 80);
const S_MARK =
    'M198 510C250 508 280 500 300 490C380 440 430 340 580 320L808 320L715 400C700 412 680 418 660 418'
    + 'L515 418C470 418 452 448 458 470C462 486 478 493 495 493L690 493C715 495 722 515 715 535'
    + 'C700 570 650 640 560 680C520 698 470 702 430 702L232 702L365 592L490 592C540 592 568 565 572 540'
    + 'C574 522 560 512 540 512L198 512Z';

const AnimatedCircle = Animated.createAnimatedComponent(Circle);
const AnimatedPath = Animated.createAnimatedComponent(Path);

// ── easing (worklets) ─────────────────────────────────
function prog(t: number, a: number, b: number) {
    'worklet';
    return Math.min(1, Math.max(0, (t - a) / (b - a)));
}
function lerp(a: number, b: number, u: number) {
    'worklet';
    return a + (b - a) * u;
}
function outCubic(u: number) {
    'worklet';
    return 1 - Math.pow(1 - u, 3);
}
function outQuint(u: number) {
    'worklet';
    return 1 - Math.pow(1 - u, 5);
}
function inOutCubic(u: number) {
    'worklet';
    return u < 0.5 ? 4 * u * u * u : 1 - Math.pow(-2 * u + 2, 3) / 2;
}
function inOutQuint(u: number) {
    'worklet';
    return u < 0.5 ? 16 * Math.pow(u, 5) : 1 - Math.pow(-2 * u + 2, 5) / 2;
}
function outBack(u: number, s: number) {
    'worklet';
    return 1 + (s + 1) * Math.pow(u - 1, 3) + s * Math.pow(u - 1, 2);
}

// Closed-form spin so the angle is exact at any t (no frame-rate drift).
const SPIN_START = 1.15, SPIN_RAMP = 0.9, OMEGA = 300, STOP_START = 3.0, STOP_LEN = 0.9;
function spinAt(t: number) {
    'worklet';
    if (t <= SPIN_START) return 0;
    const run = (x: number) => {
        const tr = x - SPIN_START;
        return tr < SPIN_RAMP ? OMEGA * tr * tr / (2 * SPIN_RAMP) : OMEGA * (SPIN_RAMP / 2 + (tr - SPIN_RAMP));
    };
    if (t <= STOP_START) return run(t);
    const ts = Math.min(t - STOP_START, STOP_LEN);
    return run(STOP_START) + OMEGA * (ts - ts * ts / (2 * STOP_LEN));
}

export type FirstSpinIntroProps = {
    background: string;
    ink: string;
    muted: string;
    dark: boolean;
    /** Home is underneath: disc and name land in its brand row. Otherwise they bow out in place. */
    landOnHome: boolean;
    onDone: () => void;
};

export function FirstSpinIntro({ background, ink, muted, dark, landOnHome, onDone }: FirstSpinIntroProps) {
    const { width, height } = useWindowDimensions();
    const insets = useSafeAreaInsets();
    const t = useSharedValue(0);
    const [wordWidth, setWordWidth] = useState(0);

    useEffect(() => {
        t.value = withTiming(AUTHORED, { duration: AUTHORED * PACE * 1000, easing: Easing.linear }, (finished) => {
            if (finished) runOnJS(onDone)();
        });
    }, [onDone, t]);

    const skip = () => {
        t.value = withTiming(AUTHORED, { duration: 260, easing: Easing.out(Easing.quad) }, (finished) => {
            if (finished) runOnJS(onDone)();
        });
    };

    // geometry
    const c0 = { x: width / 2, y: Math.round(height * 0.43) };
    const c1 = landOnHome
        ? { x: HOME_HEADER.discCenterX, y: insets.top + HOME_HEADER.rowCenterY }
        : c0;
    const s1 = landOnHome ? HOME_HEADER.discSize / 2 / R : 0.86;
    const wordY0 = c0.y + R + 46;
    const word1 = { x: HOME_HEADER.wordX, y: insets.top + HOME_HEADER.rowCenterY };

    const disc = dark ? ink : '#0A0A0A';
    const label = background;
    const grooveOnDisc = dark ? 'rgba(0,0,0,0.16)' : 'rgba(255,255,255,0.14)';
    const notch = dark ? 'rgba(0,0,0,0.38)' : 'rgba(255,255,255,0.38)';

    // ── overlay ground: Home shows through as the flight starts ──
    const groundStyle = useAnimatedStyle(() => ({
        opacity: 1 - outCubic(prog(t.value, 3.05, 3.75)),
    }));

    // whole stage bows out when there is no Home to land in, and always clears at the very end
    const stageStyle = useAnimatedStyle(() => ({
        opacity: landOnHome
            ? 1 - prog(t.value, 4.05, 4.4)
            : 1 - outCubic(prog(t.value, 3.0, 3.6)),
    }));

    // ── record flight ──
    const recordStyle = useAnimatedStyle(() => {
        const fly = inOutQuint(prog(t.value, 3.0, 3.75));
        const arcLift = landOnHome ? Math.sin(fly * Math.PI) * 26 : 0;
        const lift = 1 + 0.025 * Math.sin(prog(t.value, 1.2, 2.0) * Math.PI) * (1 - fly);
        const x = lerp(c0.x, c1.x, fly) - arcLift * 0.4;
        const y = lerp(c0.y, c1.y, fly) - arcLift;
        return {
            transform: [
                { translateX: x - MID },
                { translateY: y - MID },
                { scale: lerp(1, s1, fly) * lift },
            ],
        };
    });

    const shadowStyle = useAnimatedStyle(() => ({
        opacity: 0.5 * outCubic(prog(t.value, 1.3, 1.9)) * (1 - inOutQuint(prog(t.value, 3.0, 3.6))),
    }));

    const spinStyle = useAnimatedStyle(() => ({ transform: [{ rotate: `${spinAt(t.value)}deg` }] }));

    // ── wordmark ──
    const wordStyle = useAnimatedStyle(() => {
        const fly = landOnHome ? inOutQuint(prog(t.value, 3.06, 3.8)) : 0;
        const s = lerp(1, HOME_HEADER.wordSize / 34, fly);
        const w = wordWidth || 190;
        // RN scales around the centre; place the visual left edge / vertical centre exactly.
        const left = lerp(width / 2 - w / 2, word1.x, fly);
        const cy = lerp(wordY0, word1.y, fly) - Math.sin(fly * Math.PI) * 10;
        return {
            opacity: wordWidth ? 1 : 0,
            transform: [
                { translateX: left - (w / 2) * (1 - s) },
                { translateY: cy - 22 },
                { scale: s },
            ],
        };
    });

    const tagStyle = useAnimatedStyle(() => {
        const inU = outCubic(prog(t.value, 2.45, 2.9));
        const out = prog(t.value, 2.95, 3.2);
        return {
            opacity: inU * (1 - out) * 0.9,
            transform: [{ translateY: (1 - inU) * 8 - out * 6 }],
        };
    });

    const onWordLayout = (e: LayoutChangeEvent) => {
        const w = e.nativeEvent.layout.width;
        if (w && Math.abs(w - wordWidth) > 0.5) setWordWidth(w);
    };

    return (
        <Pressable style={StyleSheet.absoluteFill} onPress={skip} accessibilityRole="button" accessibilityLabel="StaySound">
            <Animated.View pointerEvents="none" style={[StyleSheet.absoluteFill, { backgroundColor: background }, groundStyle]} />
            <Animated.View pointerEvents="none" style={[StyleSheet.absoluteFill, stageStyle]}>
                <Rings t={t} ink={ink} c0={c0} c1={c1} s1={s1} landOnHome={landOnHome} />

                <Animated.View style={[styles.record, recordStyle]}>
                    <Animated.View style={[styles.shadow, { backgroundColor: dark ? '#000' : 'rgba(0,0,0,0.20)' }, shadowStyle]} />
                    <RecordBase t={t} ink={ink} disc={disc} />
                    <Animated.View style={[StyleSheet.absoluteFill, spinStyle]}>
                        <RecordGrooves t={t} groove={grooveOnDisc} notch={notch} />
                    </Animated.View>
                    <RecordLabel t={t} label={label} ink={ink} dark={dark} />
                </Animated.View>

                {/* measure the settled wordmark once */}
                <Text style={[styles.word, styles.measure, { letterSpacing: -0.6 }]} onLayout={onWordLayout}>{WORD}</Text>
                <Animated.View style={[styles.wordWrap, wordStyle]}>
                    {[...WORD].map((ch, i) => <Letter key={i} t={t} ch={ch} i={i} color={ink} />)}
                </Animated.View>

                <Animated.Text style={[styles.tag, { top: wordY0 + 26, color: muted }, tagStyle]}>TU MÚSICA, SIN PRISA</Animated.Text>
            </Animated.View>
        </Pressable>
    );
}

function Letter({ t, ch, i, color }: { t: SharedValue<number>; ch: string; i: number; color: string }) {
    const style = useAnimatedStyle(() => {
        const u = outQuint(prog(t.value, 2.0 + i * 0.045, 2.55 + i * 0.045));
        // tracking tightens as the name settles
        const ls = lerp(6, -0.6, outQuint(prog(t.value, 2.0, 2.9)));
        return {
            opacity: u,
            marginRight: i === WORD.length - 1 ? 0 : ls,
            transform: [{ translateY: (1 - u) * 18 }],
        };
    });
    return <Animated.Text style={[styles.word, { color }, style]}>{ch}</Animated.Text>;
}

function RecordBase({ t, ink, disc }: { t: SharedValue<number>; ink: string; disc: string }) {
    const circ = 2 * Math.PI * R;
    const dotProps = useAnimatedProps(() => {
        const inU = outBack(prog(t.value, 0.15, 0.45), 2.2);
        const out = prog(t.value, 1.05, 1.25);
        return { r: Math.max(0, 3.2 * inU * (1 - out)) };
    });
    const outlineProps = useAnimatedProps(() => {
        const draw = inOutCubic(prog(t.value, 0.45, 1.15));
        return { strokeDashoffset: circ * (1 - draw), strokeOpacity: t.value < 0.45 ? 0 : 1 };
    });
    const fillProps = useAnimatedProps(() => ({ r: 92.8 * outQuint(prog(t.value, 1.12, 1.62)) }));
    return (
        <Svg width={BOX} height={BOX} style={StyleSheet.absoluteFill}>
            <G x={MID} y={MID}>
                {GROOVES.map((r, i) => <InkGroove key={r} t={t} r={r} i={i} ink={ink} />)}
                <G rotation={-90}>
                    <AnimatedCircle r={R} fill="none" stroke={ink} strokeWidth={1.6} strokeLinecap="round"
                        strokeDasharray={[circ, circ]} animatedProps={outlineProps} />
                </G>
                <AnimatedCircle fill={ink} animatedProps={dotProps} />
                <AnimatedCircle fill={disc} animatedProps={fillProps} />
            </G>
        </Svg>
    );
}

function InkGroove({ t, r, i, ink }: { t: SharedValue<number>; r: number; i: number; ink: string }) {
    const c = 2 * Math.PI * r;
    const props = useAnimatedProps(() => {
        const u = outCubic(prog(t.value, 0.62 + i * 0.055, 1.12 + i * 0.055));
        return { strokeDashoffset: c * (1 - u), strokeOpacity: u > 0 ? 0.55 : 0 };
    });
    return (
        <G rotation={-90 + i * 47}>
            <AnimatedCircle r={r} fill="none" stroke={ink} strokeWidth={0.9} strokeLinecap="round"
                strokeDasharray={[c, c]} animatedProps={props} />
        </G>
    );
}

function arc(r: number, a0: number, a1: number) {
    const p = (a: number) => [r * Math.cos(a * Math.PI / 180), r * Math.sin(a * Math.PI / 180)];
    const [x0, y0] = p(a0), [x1, y1] = p(a1);
    return `M${x0} ${y0}A${r} ${r} 0 0 1 ${x1} ${y1}`;
}

/** Grooves on the filled disc: each appears as the fill passes its radius. */
function RecordGrooves({ t, groove, notch }: { t: SharedValue<number>; groove: string; notch: string }) {
    const notchProps = useAnimatedProps(() => ({ strokeOpacity: prog(t.value, 1.4, 1.62) }));
    return (
        <Svg width={BOX} height={BOX} style={StyleSheet.absoluteFill}>
            <G x={MID} y={MID}>
                {GROOVES.map((r, i) => <DiscGroove key={r} t={t} r={r} wide={i % 2 === 0} color={groove} />)}
                <AnimatedPath d={`${arc(74, -18, 22)} ${arc(60, 160, 186)}`} fill="none" stroke={notch}
                    strokeWidth={1.2} strokeLinecap="round" animatedProps={notchProps} />
            </G>
        </Svg>
    );
}

function DiscGroove({ t, r, wide, color }: { t: SharedValue<number>; r: number; wide: boolean; color: string }) {
    const props = useAnimatedProps(() => {
        const fillR = 92.8 * outQuint(prog(t.value, 1.12, 1.62));
        return { strokeOpacity: Math.min(1, Math.max(0, (fillR - r) / 4)) };
    });
    return <AnimatedCircle r={r} fill="none" stroke={color} strokeWidth={wide ? 1.1 : 0.6} animatedProps={props} />;
}

function RecordLabel({ t, label, ink, dark }: { t: SharedValue<number>; label: string; ink: string; dark: boolean }) {
    const labelProps = useAnimatedProps(() => ({ r: Math.max(0, 31 * outBack(prog(t.value, 1.5, 1.9), 1.9)) }));
    // SVG transform props are resolved in JS, so the S's settle is a view-level scale instead.
    const sStyle = useAnimatedStyle(() => ({
        opacity: t.value < 1.7 ? 0 : 1,
        transform: [{ scale: 0.92 + 0.08 * outBack(prog(t.value, 1.7, 2.2), 2) }],
    }));
    // A label-coloured cover slides off along the logo's 40° cut, revealing the S beneath.
    const coverProps = useAnimatedProps(() => {
        const u = outCubic(prog(t.value, 1.7, 2.15));
        const edge = lerp(-60, 60, u);
        const a = 40 * Math.PI / 180;
        const dx = Math.cos(a), dy = -Math.sin(a);
        const px = -dy, py = dx, L = 80, D = 120;
        const ex = MID + dx * edge, ey = MID + dy * edge;
        return {
            d: `M${ex + px * L} ${ey + py * L}L${ex - px * L} ${ey - py * L}`
                + `L${ex - px * L + dx * D} ${ey - py * L + dy * D}L${ex + px * L + dx * D} ${ey + py * L + dy * D}Z`,
        };
    });
    return (
        <>
            <Svg width={BOX} height={BOX} style={StyleSheet.absoluteFill}>
                <Defs>
                    <LinearGradient id="sheen" x1="0" y1="0" x2="1" y2="1">
                        <Stop offset="0.30" stopColor="#fff" stopOpacity={0} />
                        <Stop offset="0.47" stopColor="#fff" stopOpacity={0.16} />
                        <Stop offset="0.53" stopColor="#fff" stopOpacity={0.16} />
                        <Stop offset="0.70" stopColor="#fff" stopOpacity={0} />
                    </LinearGradient>
                </Defs>
                <G x={MID} y={MID}>
                    {!dark ? <SheenDisc t={t} /> : null}
                    <AnimatedCircle fill={label} animatedProps={labelProps} />
                </G>
            </Svg>
            <Animated.View style={[StyleSheet.absoluteFill, sStyle]}>
                <Svg width={BOX} height={BOX}>
                    <Defs><ClipPath id="labelClip"><Circle cx={MID} cy={MID} r={27} /></ClipPath></Defs>
                    <G x={MID} y={MID} scale={0.07}>
                        <Path d={S_MARK} fill={ink} transform="translate(-503 -511)" />
                    </G>
                    <G clipPath="url(#labelClip)">
                        <AnimatedPath fill={label} animatedProps={coverProps} />
                    </G>
                </Svg>
            </Animated.View>
        </>
    );
}

function SheenDisc({ t }: { t: SharedValue<number> }) {
    const props = useAnimatedProps(() => ({ r: 92 * outQuint(prog(t.value, 1.12, 1.62)) }));
    return <AnimatedCircle fill="url(#sheen)" animatedProps={props} />;
}

type Point = { x: number; y: number };
function Rings({ t, ink, c0, c1, s1, landOnHome }: { t: SharedValue<number>; ink: string; c0: Point; c1: Point; s1: number; landOnHome: boolean }) {
    return (
        <Svg width={RING_BOX} height={RING_BOX} style={{ position: 'absolute', left: c0.x - RING_BOX / 2, top: c0.y - RING_BOX / 2 }}>
            {[0, 1, 2, 3].map((i) => <Ring key={i} t={t} i={i} ink={ink} c0={c0} c1={c1} s1={s1} landOnHome={landOnHome} />)}
        </Svg>
    );
}

function Ring({ t, i, ink, c0, c1, s1, landOnHome }: { t: SharedValue<number>; i: number; ink: string; c0: Point; c1: Point; s1: number; landOnHome: boolean }) {
    const props = useAnimatedProps(() => {
        const born = 1.5 + i * 0.52;
        const u = prog(t.value, born, born + 1.25);
        const alive = t.value >= born && t.value <= born + 1.25 && born < 3.0;
        const fly = inOutQuint(prog(t.value, 3.0, 3.75));
        const arcLift = landOnHome ? Math.sin(fly * Math.PI) * 26 : 0;
        const scale = lerp(1, s1, fly);
        return {
            cx: RING_BOX / 2 + lerp(0, c1.x - c0.x, fly) - arcLift * 0.4,
            cy: RING_BOX / 2 + lerp(0, c1.y - c0.y, fly) - arcLift,
            r: (R + 70 * outCubic(u)) * scale,
            strokeWidth: lerp(1.6, 0.4, u),
            strokeOpacity: alive ? 0.32 * (1 - u) * (1 - u) : 0,
        };
    });
    return <AnimatedCircle fill="none" stroke={ink} animatedProps={props} />;
}

const styles = StyleSheet.create({
    record: { position: 'absolute', left: 0, top: 0, width: BOX, height: BOX },
    shadow: { position: 'absolute', left: MID - R + 6, top: MID - R + 18, width: 2 * R - 12, height: 2 * R - 12, borderRadius: R, transform: [{ scaleY: 0.96 }], opacity: 0, filter: [{ blur: 14 }] } as never,
    wordWrap: { position: 'absolute', left: 0, top: 0, height: 44, flexDirection: 'row', alignItems: 'center' },
    word: { fontFamily: 'StaySound', fontWeight: '700', fontSize: 34, includeFontPadding: false },
    measure: { position: 'absolute', left: 0, top: -200, opacity: 0 },
    tag: { position: 'absolute', left: 0, right: 0, textAlign: 'center', fontFamily: 'StaySound', fontWeight: '500', fontSize: 13, letterSpacing: 2.4 },
});

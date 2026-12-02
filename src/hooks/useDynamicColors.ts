/**
 * useDynamicColors
 *
 * Extracts colors from album artwork and:
 *   1. Returns them for local use (FullPlayer backgrounds, etc.)
 *   2. Pushes the full extracted palette to ThemeProvider so the ENTIRE
 *      app theme adapts to the artwork — but only when dynamicColors is ON.
 *
 * Performance notes:
 *   - react-native-image-colors has its own disk cache (key = URI).
 *   - We maintain an in-memory JS cache in colorExtractor.ts (120 entries).
 *   - setDynamicPalette is stable (useCallback) so it never triggers
 *     extra re-renders of this hook.
 *   - The theme useMemo in ThemeProvider only re-runs when the palette changes.
 */

import React, { useEffect, useMemo, useState } from 'react';
import { Easing, useSharedValue, withTiming } from 'react-native-reanimated';
import { AlbumColors, getImageColors } from '../services/colorExtractor';
import { deepenAlbumPalette } from '../utils/albumSurface';
import { getStayCoverColors } from '../utils/stayCoverPalette';
import { useTheme } from '../theme/ThemeProvider';

// Neutral starting palettes — initialized to a light-neutral or dark-neutral
// so that shared values don't force a dark flash before the first image loads.
const DARK_DEFAULT: AlbumColors = {
    primary: '#6750A4',
    secondary: '#625B71',
    background: '#0F0D13',
    text: '#FFFFFF',
    onPrimary: '#FFFFFF',
    onSurface: '#FFFFFF',
    accent: '#6750A4',
    isDark: true,
};

const LIGHT_DEFAULT: AlbumColors = {
    primary: '#111113',
    secondary: '#5E5E64',
    background: '#FFFFFF',
    text: '#0B0B0C',
    onPrimary: '#FFFFFF',
    onSurface: '#0B0B0C',
    accent: '#111113',
    isDark: false,
};

export function useDynamicColors(imageUri: string | undefined, options?: UseDynamicColorsOptions) {
    return useDynamicColorsWithOptions(imageUri, options);
}

interface UseDynamicColorsOptions {
    enabled?: boolean;
    /**
     * Whether the extracted palette is pushed to the global ThemeProvider.
     * Defaults to true (FullPlayer behavior). Screens that only want LOCAL
     * atmosphere colors (e.g. the Tidal redesign) pass false so they don't
     * hijack the app-wide theme while the player is showing a different track.
     */
    applyToTheme?: boolean;
    /**
     * Pull the extracted background down to a deep, low-chroma tone before it
     * is used (and before it reaches the theme). Chrome surfaces — the player
     * shell, the dock, the app background — want the artwork's *mood*, not its
     * full poster saturation. Ignored in light mode unless `alwaysDeepen` is set.
     */
    deepenDarkBackground?: boolean;
    /**
     * Always deepen the returned local palette (for immersive dark surfaces
     * like FullPlayer), while still pushing the raw artwork palette to
     * ThemeProvider in light mode so buildReadableLightDynamicColors can derive
     * clean light tints.
     */
    alwaysDeepen?: boolean;
    /**
     * Deterministic StayCover seed (title + artist) used when imageUri is missing or fails,
     * so tracks without album art still drive dynamic colors matching their generated cover.
     */
    fallbackSeed?: string;
}

export function useDynamicColorsWithOptions(imageUri: string | undefined, options?: UseDynamicColorsOptions) {
    const { config, isDark, theme, setDynamicPalette } = useTheme();
    const applyToTheme = options?.applyToTheme ?? true;

    // Theme-based fallback — adapts to light/dark app theme, unless the caller
    // hosts an always-dark immersive surface (like FullPlayer).
    const alwaysDeepen = options?.alwaysDeepen ?? false;
    const fallbackColors = useMemo<AlbumColors>(() => {
        const base: AlbumColors = {
            primary: theme.colors.primary,
            secondary: theme.colors.secondary,
            background: theme.colors.surface,
            text: theme.colors.onSurface,
            onPrimary: theme.colors.onPrimary,
            onSurface: theme.colors.onSurface,
            accent: theme.colors.primary,
            isDark,
        };
        return alwaysDeepen ? deepenAlbumPalette(base) : base;
    }, [alwaysDeepen, isDark, theme.colors.onPrimary, theme.colors.onSurface, theme.colors.primary, theme.colors.secondary, theme.colors.surface]);

    const [rawColors, setRawColors] = useState<AlbumColors>(fallbackColors);
    const [isLoading, setIsLoading] = useState(false);
    const enabled = options?.enabled ?? true;
    const deepenDark = (options?.deepenDarkBackground ?? false) && isDark;
    const fallbackSeed = options?.fallbackSeed?.trim() || '';

    // Pick the correct default based on the current app theme so shared values
    // start on the right side of the dark/light spectrum.
    const startDefault = isDark ? DARK_DEFAULT : LIGHT_DEFAULT;

    // Shared values for smooth per-frame color transitions in the UI.
    const primary = useSharedValue(startDefault.primary);
    const secondary = useSharedValue(startDefault.secondary);
    const background = useSharedValue(startDefault.background);
    const accent = useSharedValue(startDefault.accent);
    const text = useSharedValue(startDefault.text);
    const onPrimary = useSharedValue(startDefault.onPrimary);
    const onSurface = useSharedValue(startDefault.onSurface);

    const animated = useMemo(() => ({
        primary,
        secondary,
        background,
        accent,
        text,
        onPrimary,
        onSurface,
    }), [accent, background, onPrimary, onSurface, primary, secondary, text]);

    const animatePalette = React.useCallback((palette: AlbumColors) => {
        const cfg = { duration: 1200, easing: Easing.out(Easing.cubic) };
        primary.value = withTiming(palette.primary, cfg);
        secondary.value = withTiming(palette.secondary, cfg);
        background.value = withTiming(palette.background, cfg);
        accent.value = withTiming(palette.accent, cfg);
        text.value = withTiming(palette.text, cfg);
        onPrimary.value = withTiming(palette.onPrimary, cfg);
        onSurface.value = withTiming(palette.onSurface, cfg);
    }, [accent, background, onPrimary, onSurface, primary, secondary, text]);

    useEffect(() => {
        if (!enabled) {
            setRawColors(fallbackColors);
            setIsLoading(false);
            animatePalette(fallbackColors);
            return;
        }

        const applyGeneratedFallback = () => {
            if (fallbackSeed) {
                const raw = getStayCoverColors(fallbackSeed);
                const extracted = (deepenDark || alwaysDeepen) ? deepenAlbumPalette(raw) : raw;
                const forTheme = deepenDark ? extracted : raw;
                setRawColors(extracted);
                setIsLoading(false);
                animatePalette(extracted);
                if (applyToTheme && config.dynamicColors && config.style === 'material3') {
                    setDynamicPalette(forTheme);
                }
                return;
            }
            setRawColors(fallbackColors);
            setIsLoading(false);
            animatePalette(fallbackColors);
            // Not after a failed load: the theme would feed back into these colors and retry forever.
            if (!imageUri && applyToTheme && config.dynamicColors) {
                setDynamicPalette(fallbackColors);
            }
        };

        if (!imageUri) {
            applyGeneratedFallback();
            return;
        }

        let cancelled = false;
        setIsLoading(true);

        getImageColors(imageUri)
            .then((raw) => {
                if (cancelled) return;

                const extracted = (deepenDark || alwaysDeepen) ? deepenAlbumPalette(raw) : raw;
                const forTheme = deepenDark ? extracted : raw;

                setRawColors(extracted);
                setIsLoading(false);

                // Animate local shared values (for FullPlayer background, etc.)
                animatePalette(extracted);

                // Push the full palette to ThemeProvider → allows using REAL background/primary.
                if (applyToTheme && config.dynamicColors && config.style === 'material3') {
                    setDynamicPalette(forTheme);
                }
            })
            .catch(() => {
                if (cancelled) return;
                applyGeneratedFallback();
            });

        return () => {
            cancelled = true;
        };
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [alwaysDeepen, animatePalette, applyToTheme, config.dynamicColors, deepenDark, enabled, fallbackColors, fallbackSeed, imageUri, setDynamicPalette]);

    return {
        colors: rawColors,
        isLoading,
        animated,
    };
}

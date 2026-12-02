
import {
    argbFromHex,
    Hct,
    hexFromArgb,
    SchemeContent,
    SchemeExpressive,
    SchemeFidelity,
    SchemeFruitSalad,
    SchemeMonochrome,
    SchemeNeutral,
    SchemeRainbow,
    SchemeTonalSpot,
    SchemeVibrant
} from '@material/material-color-utilities';
import { ensureColorContrast, mixHexColors, pickReadableColor } from '../utils/colorContrast';

export type SchemeVariant =
    | 'expressive'
    | 'tonal-spot'
    | 'vibrant'
    | 'rainbow'
    | 'fruit-salad'
    | 'fidelity'
    | 'content'
    | 'neutral'
    | 'monochrome';

export function generateM3Palette(seedColor: string, isDark: boolean, variant: SchemeVariant = 'expressive') {
    const seed = argbFromHex(seedColor);
    const hct = Hct.fromInt(seed);

    let scheme;
    switch (variant) {
        case 'expressive':
            scheme = new SchemeExpressive(hct, isDark, 0);
            break;
        case 'vibrant':
            scheme = new SchemeVibrant(hct, isDark, 0);
            break;
        case 'rainbow':
            scheme = new SchemeRainbow(hct, isDark, 0);
            break;
        case 'fruit-salad':
            scheme = new SchemeFruitSalad(hct, isDark, 0);
            break;
        case 'fidelity':
            scheme = new SchemeFidelity(hct, isDark, 0);
            break;
        case 'content':
            scheme = new SchemeContent(hct, isDark, 0);
            break;
        case 'neutral':
            scheme = new SchemeNeutral(hct, isDark, 0);
            break;
        case 'monochrome':
            scheme = new SchemeMonochrome(hct, isDark, 0);
            break;
        case 'tonal-spot':
        default:
            scheme = new SchemeTonalSpot(hct, isDark, 0);
            break;
    }

    return {
        primary: hexFromArgb(scheme.primary),
        onPrimary: hexFromArgb(scheme.onPrimary),
        primaryContainer: hexFromArgb(scheme.primaryContainer),
        onPrimaryContainer: hexFromArgb(scheme.onPrimaryContainer),
        secondary: hexFromArgb(scheme.secondary),
        onSecondary: hexFromArgb(scheme.onSecondary),
        secondaryContainer: hexFromArgb(scheme.secondaryContainer),
        onSecondaryContainer: hexFromArgb(scheme.onSecondaryContainer),
        tertiary: hexFromArgb(scheme.tertiary),
        onTertiary: hexFromArgb(scheme.onTertiary),
        tertiaryContainer: hexFromArgb(scheme.tertiaryContainer),
        onTertiaryContainer: hexFromArgb(scheme.onTertiaryContainer),
        error: hexFromArgb(scheme.error),
        onError: hexFromArgb(scheme.onError),
        errorContainer: hexFromArgb(scheme.errorContainer),
        onErrorContainer: hexFromArgb(scheme.onErrorContainer),
        background: hexFromArgb(scheme.background),
        onBackground: hexFromArgb(scheme.onBackground),
        surface: hexFromArgb(scheme.surface),
        onSurface: hexFromArgb(scheme.onSurface),
        surfaceVariant: hexFromArgb(scheme.surfaceVariant),
        onSurfaceVariant: hexFromArgb(scheme.onSurfaceVariant),
        outline: hexFromArgb(scheme.outline),
        outlineVariant: hexFromArgb(scheme.outlineVariant),
        shadow: hexFromArgb(scheme.shadow),
        scrim: hexFromArgb(scheme.scrim),
        inverseSurface: hexFromArgb(scheme.inverseSurface),
        inverseOnSurface: hexFromArgb(scheme.inverseOnSurface),
        inversePrimary: hexFromArgb(scheme.inversePrimary),
    };
}

function normalizeSeedColor(seedColor: string) {
    return seedColor.startsWith('#') ? seedColor : `#${seedColor}`;
}

/** The app's resting accent: no hue at all, so the UI reads white/clean
 *  until album dynamic colors take over. */
export const NEUTRAL_ACCENT = '#FFFFFF';

/** Greys and white carry no hue; Material schemes would otherwise invent one
 *  (a grey seed still yields a tinted "expressive" scheme). */
export function isNeutralSeed(seedColor: string) {
    try {
        return Hct.fromInt(argbFromHex(normalizeSeedColor(seedColor))).chroma < 6;
    } catch {
        return false;
    }
}

/** Pure greyscale palette: crisp gallery white in light mode, near-black in dark,
 *  with ink/white as the accent. */
export function generateNeutralPalette(isDark: boolean) {
    const base = generateM3Palette('#777777', isDark, 'monochrome');
    if (isDark) return base;
    return {
        ...base,
        primary: '#111113',
        onPrimary: '#FFFFFF',
        primaryContainer: '#E8E8EC',
        onPrimaryContainer: '#0B0B0C',
        secondary: '#45454A',
        onSecondary: '#FFFFFF',
        secondaryContainer: '#ECECEF',
        onSecondaryContainer: '#141417',
        background: '#FFFFFF',
        onBackground: '#0B0B0C',
        surface: '#FFFFFF',
        onSurface: '#0B0B0C',
        surfaceVariant: '#F2F2F3',
        onSurfaceVariant: '#5E5E64',
        outline: '#C7C7CC',
        outlineVariant: '#E6E6E8',
        error: '#C62828',
        onError: '#FFFFFF',
        inverseSurface: '#161618',
        inverseOnSurface: '#F4F4F5',
    };
}

export function generateManualAccentPalette(
    seedColor: string,
    isDark: boolean,
    variant: SchemeVariant = 'expressive'
) {
    const normalizedSeed = normalizeSeedColor(seedColor);
    if (isNeutralSeed(normalizedSeed)) return generateNeutralPalette(isDark);
    const harmonizedPalette = generateM3Palette(normalizedSeed, isDark, variant);
    const primaryFamily =
        variant === 'fidelity'
            ? harmonizedPalette
            : generateM3Palette(normalizedSeed, isDark, 'fidelity');

    if (!isDark) {
        const background = mixHexColors('#FFFFFF', harmonizedPalette.background, 0.32);
        const surface = mixHexColors('#FFFFFF', harmonizedPalette.surface, 0.14);
        const surfaceVariant = ensureColorContrast(
            mixHexColors('#F2F2F4', harmonizedPalette.surfaceVariant, 0.42),
            surface,
            { minRatio: 1.12, targetColor: '#0B0B0C', fallbackColor: '#EFEFF2' },
        );
        const primary = ensureColorContrast(normalizedSeed, surface, {
            minRatio: 4.5,
            targetColor: '#0B0B0C',
            fallbackColor: primaryFamily.primary,
        });
        const onPrimary = pickReadableColor(primary, [
            '#FFFFFF',
            primaryFamily.onPrimary,
            '#0B0B0C',
        ]);
        const onBackground = ensureColorContrast(harmonizedPalette.onBackground, background, {
            minRatio: 11,
            targetColor: '#0B0B0C',
            fallbackColor: '#0B0B0C',
        });
        const onSurface = ensureColorContrast(harmonizedPalette.onSurface, surface, {
            minRatio: 11,
            targetColor: '#0B0B0C',
            fallbackColor: '#0B0B0C',
        });
        const onSurfaceVariant = ensureColorContrast(harmonizedPalette.onSurfaceVariant, surfaceVariant, {
            minRatio: 5.2,
            targetColor: '#0B0B0C',
            fallbackColor: '#5A5D64',
        });
        const outline = ensureColorContrast(
            mixHexColors('#C4C6CC', harmonizedPalette.outline, 0.4),
            surface,
            { minRatio: 2.0, targetColor: '#5A5D64', fallbackColor: '#A0A3AA' },
        );
        const outlineVariant = mixHexColors('#E6E6E8', harmonizedPalette.outlineVariant ?? outline, 0.35);
        return {
            ...harmonizedPalette,
            background,
            surface,
            surfaceVariant,
            onBackground,
            onSurface,
            onSurfaceVariant,
            outline,
            outlineVariant,
            primary,
            onPrimary,
            primaryContainer: primaryFamily.primaryContainer,
            onPrimaryContainer: pickReadableColor(primaryFamily.primaryContainer, [
                primaryFamily.onPrimaryContainer,
                '#0B0B0C',
                '#FFFFFF',
            ]),
            inversePrimary: primaryFamily.inversePrimary,
        };
    }

    return {
        ...harmonizedPalette,
        primary: normalizedSeed,
        onPrimary: pickReadableColor(normalizedSeed, [
            primaryFamily.onPrimary,
            harmonizedPalette.onPrimary,
            primaryFamily.onPrimaryContainer,
            harmonizedPalette.onPrimaryContainer,
        ]),
        primaryContainer: primaryFamily.primaryContainer,
        onPrimaryContainer: primaryFamily.onPrimaryContainer,
        inversePrimary: primaryFamily.inversePrimary,
    };
}

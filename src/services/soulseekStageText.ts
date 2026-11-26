import type { SoulseekStage } from './soulseekDownloadService';

/** The six steps a Soulseek download shows as a segmented bar (tagging is the sixth). */
export const SOULSEEK_STEPS = 6;

const mb = (bytes: number) => (bytes / 1_048_576).toFixed(1);

/**
 * Plain-language status for each step. Spanish first, as the app speaks; the technical
 * detail (format, MB) rides along after a dot so the native row can set it in mono.
 */
export function describeSoulseekStage(stage: SoulseekStage | { stage: 'tagging' }, language: 'es' | 'en' = 'es'): { step: number; text: string } {
    const es = language === 'es';
    switch (stage.stage) {
        case 'searching':
            return { step: 1, text: es ? 'Buscando quién la tiene…' : 'Looking for someone who has it…' };
        case 'choosing': {
            const people = stage.sources === 1
                ? (es ? '1 persona la comparte' : '1 person shares it')
                : (es ? `${stage.sources} personas la comparten` : `${stage.sources} people share it`);
            return { step: 2, text: `${people} · ${stage.format}` };
        }
        case 'requesting':
            return { step: 3, text: stage.queue && stage.queue > 0
                ? (es ? `Pidiéndola… hay ${stage.queue} antes que tú` : `Asking for it… ${stage.queue} ahead of you`)
                : (es ? 'Pidiéndola…' : 'Asking for it…') };
        case 'retrying':
            return { step: 3, text: es
                ? `Esa persona no respondió · probando con otra (${stage.attempt} de ${stage.of})`
                : `That person didn't answer · trying another (${stage.attempt} of ${stage.of})` };
        case 'downloading': {
            if (stage.total > 0) {
                const pct = Math.min(99, Math.round((stage.received / stage.total) * 100));
                return { step: 4, text: `${es ? 'Bajando' : 'Downloading'} · ${pct} % · ${mb(stage.received)} / ${mb(stage.total)} MB` };
            }
            return { step: 4, text: `${es ? 'Bajando' : 'Downloading'} · ${mb(stage.received)} MB` };
        }
        case 'verifying':
            return { step: 5, text: es ? 'Revisando que suene bien' : 'Checking it sounds right' };
        case 'tagging':
            return { step: 6, text: es ? 'Poniéndole portada y datos' : 'Adding artwork and details' };
    }
}

export function soulseekDoneText(format: string | undefined, language: 'es' | 'en' = 'es') {
    const ready = language === 'es' ? 'Lista' : 'Ready';
    const tap = language === 'es' ? 'tócala para escucharla' : 'tap to play';
    return [ready, format, tap].filter(Boolean).join(' · ');
}

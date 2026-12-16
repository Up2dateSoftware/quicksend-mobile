const WAIT = 8000;

const parts = (hex: string) => [1, 3, 5].map((at) => parseInt(hex.slice(at, at + 2), 16) || 0);

/** So much of the first colour over the second: 1 is the first one, 0 the second. */
export function mix(over: string, under: string, part: number): string {
    const [a, b] = [parts(over), parts(under)];

    return `#${a.map((v, i) => Math.round(v * part + (b[i] ?? 0) * (1 - part)).toString(16).padStart(2, '0')).join('')}`;
}

const ANDROID_FAMILIES = ['serif', 'sans-serif', 'monospace'];

/**
 * The weight to ask React Native for. On Android, a family of the phone has no 600 and gives the thin one; a font
 * of the app, asked for as bold without a file of its own for it, is dropped for the phone's: at 600, it stays.
 */
export function heavy(font: string | null, weight: number, os: string): '400' | '600' | '700' {
    const asked = weight >= 700 ? '700' : weight >= 600 ? '600' : '400';
    if (os !== 'android' || font === null || asked === '400') {
        return asked;
    }

    return ANDROID_FAMILIES.includes(font) ? '700' : '600';
}

/** A colour one can see through, of so many percent. */
export const see = (hex: string, percent: number): string => `rgba(${parts(hex).join(',')},${Math.min(100, percent) / 100})`;

/** How tall a picture is for its width, once it is there; null without one, or when it doesn't come in time. */
export function pictured(url: string | null, size: (url: string) => Promise<number>, wait = WAIT): Promise<number | null> {
    if (!url) {
        return Promise.resolve(null);
    }

    return new Promise((ready) => {
        const late = setTimeout(() => ready(null), wait);
        size(url)
            .then(ready, () => ready(null))
            .finally(() => clearTimeout(late));
    });
}

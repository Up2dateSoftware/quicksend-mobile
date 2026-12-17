/** `n` is from 1, as the server counts them. */
export type MessageButton = { n: number; label: string; action: 'link' | 'copy' | 'close'; url?: string };

/** How a message looks, worked out by the server: colours as #RRGGBB, sizes in points. */
export type MessageStyle = {
    background: string;
    /** At the bottom, when it goes from one colour to another. */
    background_to: string | null;
    background_image: string | null;
    /** How much of `background` is over the picture, in percent. */
    veil: number;
    title: string;
    text: string;
    /** A family of the phone or of the app; null: the phone's own. */
    font: string | null;
    title_size: number;
    body_size: number;
    weight: number;
    align: 'left' | 'center' | 'right';
    radius: number;
    border: number;
    border_color: string;
    /** Of a banner. */
    shadow: 'none' | 'soft' | 'strong';
    padding: number;
    overlay: string;
    overlay_opacity: number;
    close: string;
    code_border: string;
    button: string;
    button_text: string;
    /** 999: round. */
    button_radius: number;
    second_background: string | null;
    second_text: string;
    second_border: string | null;
};

/** A message of the customer's, shown over the app: what it says and when. */
export type Message = {
    id: number;
    shape: 'modal' | 'banner' | 'full';
    /** Of a banner. */
    position: 'top' | 'bottom';
    title: string;
    body: string;
    image: string | null;
    code: string | null;
    buttons: MessageButton[];
    style: MessageStyle;
    /** The cross, for who hears the screen: in the shop's language, or in Romanian from a server that doesn't say it. */
    close: string;
};

type Timed = Message & {
    on: string; // open, screen or event
    value: string;
    delay: number;
    left: number | null; // how many times it may still show; null: until a click
    every: number;
    next: number; // not before
};

const MAX_MOMENTS = 20;

const same = (name: unknown) => (typeof name === 'string' ? name.trim().toLowerCase() : '');
const text = (value: unknown) => (typeof value === 'string' ? value : '');

const STYLE: MessageStyle = {
    background: '#FFFFFF',
    background_to: null,
    background_image: null,
    veil: 0,
    title: '#111827',
    text: '#111827',
    font: null,
    title_size: 20,
    body_size: 16,
    weight: 600,
    align: 'center',
    radius: 20,
    border: 0,
    border_color: '#CFD1D4',
    shadow: 'soft',
    padding: 22,
    overlay: '#000000',
    overlay_opacity: 45,
    close: '#111827',
    code_border: '#94979E',
    button: '#111827',
    button_text: '#FFFFFF',
    button_radius: 12,
    second_background: null,
    second_text: '#111827',
    second_border: '#CFD1D4',
};
const BANNER: MessageStyle = { ...STYLE, title_size: 15, body_size: 13, align: 'left', radius: 16, padding: 14, button_radius: 9 };

/** What the server left out, or what isn't of the right kind, stays as it is here. */
export function readStyle(value: unknown, banner: boolean): MessageStyle {
    const json = (typeof value === 'object' && value !== null ? value : {}) as Record<string, unknown>;
    const style: Record<string, unknown> = { ...(banner ? BANNER : STYLE) };
    for (const key of Object.keys(style)) {
        const said = json[key];
        const optional = STYLE[key as keyof MessageStyle] === null || key === 'second_border';
        if (typeof STYLE[key as keyof MessageStyle] === 'number') {
            style[key] = typeof said === 'number' && Number.isFinite(said) ? Math.max(0, said) : style[key];
        } else if (text(said) || (optional && said === null)) {
            style[key] = said;
        }
    }

    return style as MessageStyle;
}

export function readMessage(value: unknown, now: number): Timed | null {
    const json = (typeof value === 'object' && value !== null ? value : {}) as Record<string, any>;
    if (typeof json.id !== 'number' || !['modal', 'banner', 'full'].includes(json.shape)) {
        return null;
    }

    return {
        id: json.id,
        shape: json.shape,
        position: json.position === 'top' ? 'top' : 'bottom',
        title: text(json.title),
        body: text(json.body),
        image: text(json.image) || null,
        code: text(json.code) || null,
        buttons: (Array.isArray(json.buttons) ? json.buttons : []).filter((b) => text(b?.label) && ['link', 'copy', 'close'].includes(b?.action)),
        style: readStyle(json.style, json.shape === 'banner'),
        close: text(json.words?.close) || 'Închide',
        on: text(json.on) || 'open',
        value: same(json.value),
        delay: (Number(json.delay) || 0) * 1000,
        left: typeof json.left === 'number' ? json.left : null,
        every: (Number(json.every) || 0) * 1000,
        next: now + (Number(json.wait) || 0) * 1000,
    };
}

/**
 * Which message shows and when: one at a time, at its moment, as often as it may. It knows nothing of
 * the network or of the screen; the engine asks the server and tells it what happened to each.
 */
export class Messages {
    private show: (message: Message) => void;
    private list: Timed[] = [];
    private loaded = false;
    /** What happened before the server answered, in order. */
    private moments: { on: string; value: string }[] = [];
    private planned: { message: Timed; at: number } | null = null;
    showing: Timed | null = null;
    held = false;

    constructor(show: (message: Message) => void) {
        this.show = show;
    }

    /** Someone else, or an opening that has to wait for what the server says now. */
    unload(keepMoments: boolean): void {
        this.loaded = false;
        this.list = [];
        this.planned = null;
        this.moments = keepMoments ? this.moments : [];
    }

    load(messages: Timed[], now: number): void {
        this.list = messages;
        this.loaded = true;
        // A message planned before may be over, or someone else's.
        if (this.planned && !messages.some((m) => m.id === this.planned!.message.id)) {
            this.planned = null;
        }
        const before = this.moments;
        this.moments = [];
        for (const { on, value } of before) {
            if (!this.planned && !this.showing) {
                this.happened(on, value, now);
            }
        }
    }

    happened(on: string, name: string, now: number): void {
        const value = same(name);
        // Gone from its screen before its time.
        if (on === 'screen' && this.planned?.message.on === 'screen' && this.planned.message.value !== value) {
            this.planned = null;
        }
        if (!this.loaded) {
            this.moments = [...this.moments, { on, value }].slice(-MAX_MOMENTS);

            return;
        }
        if (this.planned || this.showing) {
            return;
        }
        const message = this.list.find((m) => m.on === on && (on === 'open' || m.value === value) && (m.left ?? 1) > 0 && now >= m.next);
        if (message) {
            this.planned = { message, at: now + message.delay };
            this.tick(now);
        }
    }

    tick(now: number): void {
        const planned = this.planned;
        if (planned && !this.held && !this.showing && now >= planned.at) {
            this.planned = null;
            this.showing = planned.message;
            this.show(planned.message);
        }
    }

    /** It is on the screen. */
    shown(now: number): void {
        const message = this.list.find((m) => m.id === this.showing?.id);
        if (message) {
            message.left = message.left === null ? null : message.left - 1;
            message.next = now + message.every;
        }
    }

    gone(clicked: boolean): void {
        if (clicked) {
            this.list = this.list.filter((m) => m.id !== this.showing?.id);
        }
        this.showing = null;
    }

    background(): void {
        this.planned = null;
    }

    get wake(): number | null {
        return this.held || this.showing ? null : (this.planned?.at ?? null);
    }
}

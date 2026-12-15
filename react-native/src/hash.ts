/** SHA-256, in hex: Hermes has none, and one small function is not worth a dependency. */
export function sha256(text: string): string {
    const bytes = utf8(text);
    const bits = bytes.length * 8;
    bytes.push(0x80);
    while (bytes.length % 64 !== 56) {
        bytes.push(0);
    }
    for (let shift = 56; shift >= 0; shift -= 8) {
        bytes.push(Math.floor(bits / 2 ** shift) & 0xff);
    }
    const h = first(8, 2);
    const k = first(64, 3);
    const w = new Array<number>(64);
    for (let at = 0; at < bytes.length; at += 64) {
        for (let i = 0; i < 64; i++) {
            if (i < 16) {
                const j = at + i * 4;
                w[i] = ((bytes[j]! << 24) | (bytes[j + 1]! << 16) | (bytes[j + 2]! << 8) | bytes[j + 3]!) | 0;
            } else {
                const a = w[i - 15]!;
                const b = w[i - 2]!;
                w[i] = (w[i - 16]! + (turn(a, 7) ^ turn(a, 18) ^ (a >>> 3)) + w[i - 7]! + (turn(b, 17) ^ turn(b, 19) ^ (b >>> 10))) | 0;
            }
        }
        const v = h.slice();
        for (let i = 0; i < 64; i++) {
            const [a, b, c, , e, f, g, last] = v as [number, number, number, number, number, number, number, number];
            const t1 = (last + (turn(e, 6) ^ turn(e, 11) ^ turn(e, 25)) + ((e & f) ^ (~e & g)) + k[i]! + w[i]!) | 0;
            const t2 = ((turn(a, 2) ^ turn(a, 13) ^ turn(a, 22)) + ((a & b) ^ (a & c) ^ (b & c))) | 0;
            v.pop();
            v.unshift((t1 + t2) | 0);
            v[4] = (v[4]! + t1) | 0;
        }
        for (let i = 0; i < 8; i++) {
            h[i] = (h[i]! + v[i]!) | 0;
        }
    }

    return h.map((n) => (n >>> 0).toString(16).padStart(8, '0')).join('');
}

const turn = (n: number, by: number) => (n >>> by) | (n << (32 - by));

/** The first 32 bits after the point of the square or cube roots of the first primes. */
function first(count: number, root: number): number[] {
    const out: number[] = [];
    for (let n = 2; out.length < count; n++) {
        let prime = true;
        for (let d = 2; d * d <= n; d++) {
            prime = prime && n % d !== 0;
        }
        if (prime) {
            const r = n ** (1 / root);
            out.push(((r - Math.floor(r)) * 2 ** 32) | 0);
        }
    }

    return out;
}

/** A text's bytes in UTF-8; half of a pair, alone, becomes U+FFFD, as everywhere. */
export function utf8(text: string): number[] {
    const out: number[] = [];
    for (const c of text) {
        let n = c.codePointAt(0)!;
        if (n >= 0xd800 && n <= 0xdfff) {
            n = 0xfffd;
        }
        if (n < 0x80) {
            out.push(n);
        } else if (n < 0x800) {
            out.push(0xc0 | (n >> 6), 0x80 | (n & 63));
        } else if (n < 0x10000) {
            out.push(0xe0 | (n >> 12), 0x80 | ((n >> 6) & 63), 0x80 | (n & 63));
        } else {
            out.push(0xf0 | (n >> 18), 0x80 | ((n >> 12) & 63), 0x80 | ((n >> 6) & 63), 0x80 | (n & 63));
        }
    }

    return out;
}

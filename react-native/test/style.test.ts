import assert from 'node:assert/strict';
import { test } from 'node:test';
import { readMessage, readStyle } from '../src/messages.ts';
import { heavy, mix, pictured, see } from '../src/paint.ts';

test('the style is taken as the server says it', () => {
    const said = {
        background: '#0F172A', background_to: '#7C3AED', background_image: 'https://magazin.ro/iarna.jpg', veil: 40, title: '#FFFFFF', text: '#E2E8F0', font: 'Georgia', title_size: 26, body_size: 18, weight: 700,
        align: 'left', radius: 0, border: 2, border_color: '#FDBA74', shadow: 'none', padding: 30, overlay: '#431407', overlay_opacity: 60, close: '#FFFFFF', code_border: '#94A3B8', button: '#C2410C',
        button_text: '#FFEDD5', button_radius: 999, second_background: '#FED7AA', second_text: '#111827', second_border: null,
    };
    assert.deepEqual(readStyle(said, false), said);
    assert.deepEqual(readMessage({ id: 1, shape: 'modal', style: said }, 0)?.style, said);
});

test('what is missing or wrong has a value', () => {
    const plain = readStyle(undefined, true);
    assert.deepEqual([plain.title_size, plain.body_size, plain.radius, plain.padding, plain.align], [15, 13, 16, 14, 'left']);
    const wrong = readStyle({ background: 7, title_size: 'mare', radius: -5, font: null, text: null }, false);
    assert.deepEqual([wrong.background, wrong.title_size, wrong.radius, wrong.font, wrong.text], ['#FFFFFF', 20, 0, null, '#111827']);
});

test('a font of the app stays on Android, and a family of the phone is bold there', () => {
    assert.deepEqual([700, 600, 400].map((w) => heavy('Pacifico', w, 'android')), ['600', '600', '400']);
    assert.deepEqual([700, 600, 400].map((w) => heavy('serif', w, 'android')), ['700', '700', '400']);
    assert.deepEqual([700, 600, 400].map((w) => heavy(null, w, 'android')), ['700', '600', '400']);
    assert.deepEqual([700, 600, 400].map((w) => heavy('Pacifico', w, 'ios')), ['700', '600', '400']);
});

test('colours are mixed, and pictures waited for, but not for ever', async () => {
    assert.equal(mix('#FFFFFF', '#000000', 0.5), '#808080');
    assert.equal(see('#0F172A', 45), 'rgba(15,23,42,0.45)');
    assert.equal(await pictured(null, () => Promise.resolve(1)), null);
    assert.equal(await pictured('x', () => Promise.resolve(0.5)), 0.5);
    assert.equal(await pictured('x', () => Promise.reject(new Error('404'))), null);
    assert.equal(await pictured('x', () => new Promise(() => undefined), 5), null);
});

test('the cross is called as the server says, or in Romanian', () => {
    const close = (words?: unknown) => readMessage({ id: 1, shape: 'modal', words }, 0)?.close;
    assert.equal(close({ close: 'Close', copied: 'Copied' }), 'Close');
    assert.deepEqual([close(), close({ close: '' }), close({ close: 7 }), close('x')], ['Închide', 'Închide', 'Închide', 'Închide']);
});

import assert from 'node:assert/strict';
import { test } from 'node:test';
import { edges } from '../src/edges.ts';

test('a message stays clear of the status bar, the island, the home line and the navigation', () => {
    assert.deepEqual(edges({ os: 'ios', width: 402, height: 874 }), { top: 59, bottom: 34 }); // iPhone 17 Pro
    assert.deepEqual(edges({ os: 'ios', width: 874, height: 402 }), { top: 0, bottom: 21 });
    assert.deepEqual(edges({ os: 'ios', width: 375, height: 667 }), { top: 20, bottom: 0 }); // iPhone SE
    assert.deepEqual(edges({ os: 'ios', width: 820, height: 1180, pad: true }), { top: 24, bottom: 20 });
    assert.deepEqual(edges({ os: 'android', width: 412, height: 915, statusBar: 24, version: 34 }), { top: 24, bottom: 0 });
    assert.deepEqual(edges({ os: 'android', width: 412, height: 915, statusBar: 24, version: 37 }), { top: 24, bottom: 48 });
});

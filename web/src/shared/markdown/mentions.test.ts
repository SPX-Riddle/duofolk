import { expect, it } from 'vitest';
import { mentionIds, mentionRanges, mentionSegments } from './mentions';

const lin = { id: '2', label: '@Lin' };
const all = { id: 'all', label: '@所有人' };

it('only counts whole space-separated tokens, so emails and longer names stay plain text', () => {
  expect(mentionRanges('@Lin hi a@Lin.com @Linda @Lin', [lin])).toEqual([
    { start: 0, end: 4, id: '2' },
    { start: 25, end: 29, id: '2' },
  ]);
});

it('sends each person once and "all" on its own', () => {
  expect(mentionIds('@Lin and @Lin', [lin])).toEqual(['2']);
  expect(mentionIds('@所有人 @Lin', [lin, all])).toEqual(['all']);
  expect(mentionIds('no mention', [lin])).toEqual([]);
});

it('splits display segments around mentions', () => {
  expect(mentionSegments('hi @Lin !', ['@Lin'])).toEqual([
    { text: 'hi ', mention: false },
    { text: '@Lin', mention: true },
    { text: ' !', mention: false },
  ]);
});

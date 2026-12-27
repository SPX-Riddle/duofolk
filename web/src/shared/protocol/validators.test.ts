import { describe, expect, it } from 'vitest';
import { validateWebFrame } from './validators';

const turnStream = (data: Record<string, unknown>) => ({
  type: 'turnStream',
  data: {
    conversationId: '4',
    turnId: '7',
    agentId: '3',
    triggerMessageId: '8',
    streamType: 'reply',
    streamSeq: '1',
    operation: 'replace',
    text: 'replacement',
    ...data,
  },
});

describe('validateWebFrame turnStream reset', () => {
  it('accepts a typed text replacement reset', () => {
    expect(validateWebFrame(turnStream({ reset: true }))).toBe(true);
  });

  it('rejects reset on the process stream and non-boolean reset values', () => {
    expect(validateWebFrame(turnStream({ streamType: 'thinking', reset: true }))).toBe(false);
    expect(validateWebFrame(turnStream({ reset: 'true' }))).toBe(false);
  });

  it('rejects the deprecated stream kind field', () => {
    expect(validateWebFrame(turnStream({ kind: 'reply' }))).toBe(false);
  });
});

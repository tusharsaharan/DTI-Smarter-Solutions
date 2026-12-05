import { describe, expect, it } from 'vitest';
import { classifyWord, tokenize } from './hinglish';

describe('Hinglish typing pad heuristic', () => {
  it('classifies English, romanized Hindi, and Devanagari words', () => {
    expect(classifyWord('tomorrow')).toBe('en');
    expect(classifyWord('kal')).toBe('hi');
    expect(classifyWord('nahi!')).toBe('hi');
    expect(classifyWord('नमस्ते')).toBe('hi');
  });

  it('tokenizes mixed code-switched sentences cleanly', () => {
    const tokens = tokenize('  kal   class nahi   hai  ');
    expect(tokens).toEqual([
      { text: 'kal', lang: 'hi' },
      { text: 'class', lang: 'en' },
      { text: 'nahi', lang: 'hi' },
      { text: 'hai', lang: 'hi' },
    ]);
  });
});

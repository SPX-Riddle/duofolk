type PasswordIssue = 'empty' | 'short' | 'long' | 'categories';

export function passwordIssue(value: string): PasswordIssue | undefined {
  const length = Array.from(value).length;
  if (!length) return 'empty';
  if (length < 8) return 'short';
  if (length > 16) return 'long';
  const categories = new Set<string>();
  for (const character of value) {
    if (/\p{L}/u.test(character)) categories.add('letter');
    else if (/\p{Nd}/u.test(character)) categories.add('number');
    else if (/\p{P}|\p{S}/u.test(character)) categories.add('symbol');
  }
  return categories.size >= 2 ? undefined : 'categories';
}

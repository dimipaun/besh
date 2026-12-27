// Mirror of the server lexer (core/.../lang/lex/Lexer.java): the same word breaks, quoting and nesting rules.
// Anything the mirror is unsure of (a lex error, an unterminated quote) means: nothing is typed.
// It mirrors the lexer, not the parser: a script that lexes but does not parse may still name its `@` words.
const isBreak = (c: string): boolean => c === ' ' || c === '\t' || c === '\r' || c === '\n' || c === '|' || c === ';' || c === '&' || c === '<' || c === '>'
  || c < ' ' || c === '\x7f';
const isControl = (c: string): boolean => (c < ' ' && c !== '\t' && c !== '\r' && c !== '\n') || c === '\x7f';
const isWordEnd = (c: string): boolean => isBreak(c) || c === "'" || c === '"' || c === '$';

/** Index after the group opened at `from` (one of ( { [ "), or -1 on a lex error. */
function group(s: string, from: number): number {
  const open = [s[from]];
  let k = from + 1;
  while (open.length) {
    if (k >= s.length) return -1;
    const c = s[k], q = open[open.length - 1] === '"';
    if (q && c === '\\') k += 2;
    else if (q && c === '"') { open.pop(); k++; }
    else if (!q && c === "'") { const e = s.indexOf("'", k + 1); if (e < 0) return -1; k = e + 1; }
    else if (!q && c === '"') open.push(s[k++]);
    else if ((c === '(' || c === '{' || c === '[') ? !q : q && c === '$' && (s[k + 1] === '(' || s[k + 1] === '{')) {
      if (c === '$') k++;
      open.push(s[k++]);
    } else if (!q && (c === ')' || c === '}' || c === ']')) {
      const o = open.pop();
      if (c !== (o === '(' ? ')' : o === '{' ? '}' : ']')) return -1;
      k++;
    } else k++;
  }
  return k;
}

/**
 * The `@` words the user typed literally: inputs, and `> @path` targets. A path counts only when it starts a
 * token (not mid-word), and holds no quote, backslash, `$`, backtick, brace or parenthesis.
 */
export function typedPaths(s: string): { inputs: Set<string>; targets: Set<string> } {
  const inputs = new Set<string>(), targets = new Set<string>();
  const none = { inputs: new Set<string>(), targets: new Set<string>() };
  if (/\r(?!\n)/.test(s)) return none; // the server ends a line at a lone CR; this mirror does not
  let prev: string | null = null, i = 0;
  const op = (o: string, n: number) => { prev = o; i += n; };
  while (i < s.length) {
    const c = s[i];
    let e = -1; // end of a token the switch below skips
    if (c === '\\' && s[i + 1] === '\n') { i += 2; continue; }
    if (c === '\\' && s[i + 1] === '\r' && s[i + 2] === '\n') { i += 3; continue; }
    if (isControl(c)) return none;
    if (c === ' ' || c === '\t' || c === '\r') { i++; continue; }
    if (c === '\n') { if (prev === '>' || prev === '>>' || prev === '<') return none; op('\n', 1); continue; }
    if (c === '#' && (i === 0 || isBreak(s[i - 1]))) { while (i < s.length && s[i] !== '\n') i++; continue; }
    if (c === '|' || c === ';' || c === '<') { op(c === '|' && s[i + 1] === '|' ? '||' : c, c === '|' && s[i + 1] === '|' ? 2 : 1); continue; }
    if (c === '>') { op(s[i + 1] === '>' ? '>>' : '>', s[i + 1] === '>' ? 2 : 1); continue; }
    if (c === '&') { if (s[i + 1] !== '&') return none; op('&&', 2); continue; }
    if (c === "'") { e = s.indexOf("'", i + 1); if (e < 0) return none; e++; }
    else if (c === '"' || c === '[') e = group(s, i);
    else if (c === '$') {
      const n = s[i + 1] ?? '';
      if (n === '(' || n === '{') e = group(s, i + 1);
      else if (n === '?') e = i + 2;
      else if (/^[\p{L}_]$/u.test(n)) {
        e = i + 1;
        for (;;) {
          while (e < s.length && /^[\p{L}\p{Nd}_]$/u.test(s[e])) e++;
          if (!(s[e] === '.' && e + 1 < s.length && /^[\p{L}_]$/u.test(s[e + 1]))) break;
          e++;
        }
      } else e = i + 1;
    } else if (c === '{') {
      let j = i + 1;
      while (j < s.length && ' \t\n\r'.includes(s[j])) j++;
      e = s[j] === '"' || s[j] === "'" ? group(s, i) : i + 1;
    } else if (c === '}') e = i + 1;
    else if (c === '@') {
      e = i + 1;
      while (e < s.length && !isBreak(s[e])) e++;
      const word = s.slice(i, e);
      if (word.length > 1 && !/['"\\$`{}()]/.test(word) && (i === 0 || isBreak(s[i - 1])) && prev !== '>>') {
        (prev === '>' ? targets : inputs).add(word.slice(1)); // `>>` target: neither (ambiguous)
      }
    } else if (s.startsWith('...', i)) e = i + 3;
    else { e = i + 1; while (e < s.length && !isWordEnd(s[e])) e++; }
    if (e < 0) return none;
    i = e; prev = 'word';
  }
  return { inputs, targets };
}

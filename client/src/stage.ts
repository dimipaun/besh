/**
 * The file URL, when it is http or https without a user name or password and, unless it has the endpoint's origin, does not
 * name a loopback, link-local or private host. The error never holds the URL.
 * shortcut: a public name that resolves to a private address passes; to refuse it, the fetch must connect to an address checked here.
 */
export function stageUrl(url: string, endpoint: string): URL {
  let u: URL | undefined;
  try { u = new URL(url); } catch { /* its message can hold the URL */ }
  if (!u || !/^https?:$/.test(u.protocol) || u.username || u.password
    || (u.origin !== new URL(endpoint).origin && isPrivate(u.hostname))) throw new Error('the URL is not allowed');
  return u;
}

/** For the `hostname` of a URL, which has every IPv4 and IPv6 address in one spelling already. */
function isPrivate(hostname: string): boolean {
  const h = hostname.replace(/^\[|\]$/g, '').replace(/\.+$/, '');
  if (h === 'localhost' || h.endsWith('.localhost')) return true;
  let v4 = /^\d+\.\d+\.\d+\.\d+$/.test(h) ? h : '';
  if (h.includes(':')) {
    // ::, ::1, fc00::/7, fe80::/9 and up, multicast; local NAT64, 6to4 and Teredo, which can carry any IPv4 address
    if (/^::1?$|^f[cd]|^fe[89a-f]|^ff|^64:ff9b:1:|^2002:|^2001:0?:/.test(h)) return true;
    // ::ffff:a.b.c.d, ::ffff:0:a.b.c.d, NAT64 64:ff9b::/96 and IPv4-compatible ::a.b.c.d all end in two hex groups
    const mapped = /^(?:::ffff:(?:0:)?|64:ff9b::|::)([0-9a-f]{1,4}):([0-9a-f]{1,4})$/.exec(h);
    if (!mapped) return false;
    const [high, low] = [parseInt(mapped[1]!, 16), parseInt(mapped[2]!, 16)];
    v4 = `${high >> 8}.${high & 255}.${low >> 8}.${low & 255}`;
  }
  if (!v4) return false;
  const [a, b, c] = v4.split('.').map(Number) as [number, number, number];
  return a === 0 || a === 10 || a === 127 || a >= 224 || (a === 100 && b >= 64 && b < 128) || (a === 169 && b === 254)
    || (a === 172 && b >= 16 && b < 32) || (a === 192 && (b === 168 || (b === 0 && c === 0))) || (a === 198 && (b === 18 || b === 19));
}

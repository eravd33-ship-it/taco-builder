// The same rules as the phone app (Rules.kt, Channels.kt). No browser APIs here, so all of it is unit tested.
// Times are milliseconds since 1970.

export const MINUTE = 60_000;

/** "Something important": everything is off for an hour. */
export const IMPORTANT_MS = 60 * MINUTE;

/** After finishing a task TikTok and the blocked channels are open for a while. Shorts have their own time. */
export const FREE_MS = 15 * MINUTE;

/** Shorts are open for some minutes of watching, and then closed for some hours. What can be chosen for each. */
export const LIMITS = [5, 10, 15, 20, 30, 45, 60];
export const BREAKS = [1, 2, 3, 4, 6];
const LONGEST_BREAK_MS = Math.max(...BREAKS) * 60 * MINUTE;

/** Two looks at Shorts further apart than this are not one stretch of watching: the computer slept, for example. */
const GAP_MS = 2500;

export const DEFAULTS = {
  switchedOff: false,
  army: false,
  hours: [], // {days: [0..6], start, end}, Sunday is 0, minutes since midnight
  importantUntil: 0,
  freeUntil: 0,
  tasks: [], // {id, title, steps: [{text, done}], done}
  channels: [],
  limitMin: 30,
  breakHours: 6,
  shorts: { watchedMs: 0, lastSeen: 0, breakUntil: 0 },
};

// --- on or off ---

/** May cross midnight; the same start and end means the whole day. */
export function inHours(h, date) {
  const m = date.getHours() * 60 + date.getMinutes();
  const today = h.days.includes(date.getDay());
  const yesterday = h.days.includes((date.getDay() + 6) % 7);
  if (h.start === h.end) return today;
  if (h.start < h.end) return today && m >= h.start && m < h.end;
  return (today && m >= h.start) || (yesterday && m < h.end);
}

/** Twice the length is the limit, so a clock that was moved back cannot switch the app off for good. */
const running = (until, now, length) => until > now && until - now <= 2 * length;

/** Why the red screen may not appear right now, or null. */
export function offReason(st, now, shorts = false) {
  if (st.switchedOff) return 'SWITCHED_OFF';
  if (st.army) return 'ARMY';
  if (st.hours.some((h) => inHours(h, new Date(now)))) return 'HOURS';
  if (running(st.importantUntil, now, IMPORTANT_MS)) return 'IMPORTANT';
  if (!shorts && running(st.freeUntil, now, FREE_MS)) return 'TASK_DONE';
  return null;
}

// --- the time for Shorts ---

export const inBreak = ({ shorts }, now) => running(shorts.breakUntil, now, LONGEST_BREAK_MS);

const breakMs = (st) => st.breakHours * 60 * MINUTE;

/** What was watched since the last break. As long without Shorts as a break, by choice or in one, starts it again. */
const used = (st, now) => (st.shorts.breakUntil !== 0 || now - st.shorts.lastSeen >= breakMs(st) ? 0 : st.shorts.watchedMs);

export const left = (st, now) => (inBreak(st, now) ? 0 : Math.max(0, st.limitMin * MINUTE - used(st, now)));

/** The new value of "shorts" after watching for [ms]. */
export function watched(st, now, ms) {
  if (inBreak(st, now)) return st.shorts;
  const watchedMs = used(st, now) + ms;
  return watchedMs >= st.limitMin * MINUTE
    ? { watchedMs: 0, lastSeen: now, breakUntil: now + breakMs(st) }
    : { watchedMs, lastSeen: now, breakUntil: 0 };
}

// --- what is on the screen ---

const TIKTOK_APPS = ['com.zhiliaoapp.musically', 'com.ss.android.ugc.trill', 'com.zhiliaoapp.musically.go', 'com.ss.android.ugc.trill.go'];
const TIKTOK_WINDOWS = '9nh2gph4jzs4';

/** Uploading a video and signing in to other services are work, not the feed. */
const TIKTOK_WORK = /^\/(tiktokstudio|creator-center|creator|upload|login|logout|signup|v2\/auth|auth)(\/|$)/;

/** 'shorts', 'tiktok', 'store' or null. */
export function kindOf(address) {
  let url;
  try {
    url = new URL(address);
  } catch {
    return null;
  }
  const path = url.pathname.toLowerCase();
  switch (url.hostname) {
    case 'www.youtube.com':
    case 'm.youtube.com':
      return /^\/shorts(\/|$)/.test(path) ? 'shorts' : null;
    case 'www.tiktok.com':
    case 'm.tiktok.com':
      return TIKTOK_WORK.test(path) ? null : 'tiktok';
    case 'play.google.com':
      return path === '/store/apps/details' && TIKTOK_APPS.includes(url.searchParams.get('id')) ? 'store' : null;
    case 'apps.microsoft.com':
      return path.split('/').includes(TIKTOK_WINDOWS) ? 'store' : null;
    default:
      return null;
  }
}

/** Without invisible direction marks, upper case and the @. A link to a channel counts as its @name. */
export function channelKey(text) {
  const link = /youtube\.com\/@([^/?#\s]+)/i.exec(text);
  let name = text;
  if (link) {
    try {
      name = decodeURIComponent(link[1]);
    } catch {
      name = link[1];
    }
  }
  return name.normalize('NFKC').replace(/\p{Cf}/gu, '').replace(/\s+/g, ' ').trim().toLowerCase().replace(/^@/, '');
}

/** The entry in the user's list that is this channel, or null. [names] are the names the page gives it. */
export function blockedChannel(channels, names) {
  const keys = names.map(channelKey).filter(Boolean);
  return channels.find((c) => channelKey(c) && keys.includes(channelKey(c))) ?? null;
}

/** One line for each channel. */
export function addChannels(channels, text) {
  const all = [...channels];
  for (const line of text.split('\n').map((l) => l.replace(/\p{Cf}/gu, '').trim())) {
    if (!channelKey(line) || all.some((c) => channelKey(c) === channelKey(line))) continue;
    const link = /youtube\.com\/@/i.test(line);
    all.push(link ? '@' + channelKey(line) : line);
  }
  return all;
}

/**
 * One look at a page that is on the screen now.
 * [page] is {url, names, playing}. Returns {stop, channel, shorts, again}: why to stop ('shorts', 'tiktok', 'store',
 * 'channel') or null, the new count of the time if it changed, and whether this page needs another look.
 */
export function look(st, now, page) {
  const kind = kindOf(page.url);
  const channel = blockedChannel(st.channels, page.names ?? []);
  const again = kind !== null || channel !== null;
  const nothing = { stop: null, channel, again };
  if (offReason(st, now, true)) return nothing;
  const free = offReason(st, now) !== null; // After a task. The time for Shorts and the break go on as usual.
  if (kind === 'shorts' && inBreak(st, now)) return { ...nothing, stop: 'shorts' };
  if (channel !== null && !free) return { ...nothing, stop: 'channel' }; // A blocked channel has no time at all.
  if (kind === 'shorts') {
    if (!page.playing) return nothing;
    const gap = now - st.shorts.lastSeen;
    const shorts = watched(st, now, gap > 0 && gap <= GAP_MS ? gap : 0);
    return { ...nothing, shorts, stop: inBreak({ shorts }, now) ? 'shorts' : null };
  }
  return kind !== null && !free ? { ...nothing, stop: kind } : nothing;
}

// --- tasks: only ever changed by ticking them. Leaving the red screen changes nothing. ---

export const started = (t) => !t.done && t.steps.some((s) => s.done);
export const currentTask = (all) => all.find(started) ?? all.find((t) => !t.done) ?? null;
export const tick = (all, id, step, done) =>
  all.map((t) => (t.id === id ? { ...t, steps: t.steps.map((s, i) => (i === step ? { ...s, done } : s)) } : t));
export const finish = (all, id) => all.map((t) => (t.id === id ? { ...t, done: true } : t));
export const reopen = (all, id) =>
  all.map((t) => (t.id === id ? { ...t, done: false, steps: t.steps.map((s) => ({ ...s, done: false })) } : t));

/** The first line is the task, every further line is a step. */
export function parseTask(id, text) {
  const [title, ...steps] = text.split('\n').map((l) => l.trim()).filter(Boolean);
  return title ? { id, title, steps: steps.map((s) => ({ text: s, done: false })), done: false } : null;
}

// --- texts ---

/** A time to show, such as 05:12. */
export const clock = (ms) => new Date(ms).toTimeString().slice(0, 5);
export const hoursText = (n) => (n === 1 ? 'שעה' : n === 2 ? 'שעתיים' : `${n} שעות`);
export const leftText = (ms) => (ms <= MINUTE ? 'נשארה דקה אחרונה' : `נשארו ${Math.ceil(ms / MINUTE)} דקות`);
export const minutes = (min) => `${String(Math.floor(min / 60)).padStart(2, '0')}:${String(min % 60).padStart(2, '0')}`;

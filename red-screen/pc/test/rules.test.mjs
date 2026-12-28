import assert from 'node:assert/strict';
import test from 'node:test';
import * as r from '../extension/rules.js';

const now = new Date(2026, 11, 27, 12, 0).getTime(); // a Sunday
const state = (values = {}) => ({ ...structuredClone(r.DEFAULTS), ...values });
const YT = 'https://www.youtube.com';
const short = { url: `${YT}/shorts/abc`, names: [], playing: true };
const stop = (st, page, at = now) => r.look(st, at, { names: [], playing: true, ...page }).stop;

test('what is stopped', () => {
  for (const url of [`${YT}/shorts/abc`, `${YT}/shorts`, 'https://m.youtube.com/shorts/x?feature=share']) assert.equal(r.kindOf(url), 'shorts', url);
  for (const url of ['https://www.tiktok.com/', 'https://www.tiktok.com/@someone/video/1', 'https://www.tiktok.com/download', 'https://m.tiktok.com/v/1', 'https://www.tiktok.com/uploaders']) assert.equal(r.kindOf(url), 'tiktok', url);
  assert.equal(r.kindOf('https://play.google.com/store/apps/details?id=com.zhiliaoapp.musically&hl=he'), 'store');
  assert.equal(r.kindOf('https://apps.microsoft.com/detail/9NH2GPH4JZS4?hl=he-IL'), 'store');
});

test('what is never stopped', () => {
  for (const url of [
    `${YT}/`, `${YT}/watch?v=abc`, `${YT}/@channel/shorts`, `${YT}/hashtag/x/shorts`, `${YT}/shortsighted`, 'https://studio.youtube.com/channel/x/videos/short',
    'https://www.tiktok.com/tiktokstudio/upload', 'https://www.tiktok.com/upload?lang=he', 'https://www.tiktok.com/v2/auth/authorize/?client_key=x', 'https://www.tiktok.com/login',
    'https://web.whatsapp.com/', 'https://play.google.com/store/apps/details?id=com.whatsapp', 'https://play.google.com/store/search?q=tiktok',
    'https://apps.microsoft.com/detail/9nksqgp7f2nh', 'https://example.com/shorts/', 'not an address', '',
  ]) {
    assert.equal(r.kindOf(url), null, url);
    assert.equal(stop(state(), { url }), null, url);
  }
});

const HOUR = 60 * r.MINUTE;
const shorts = (values, more = {}) => state({ limitMin: 60, ...more, shorts: { ...r.DEFAULTS.shorts, ...values } });

test('an hour of Shorts, then six hours of break', () => {
  let st = shorts();
  const watch = (at, ms) => { st = { ...st, shorts: r.watched(st, at, ms) }; };
  assert.equal(r.left(st, now), HOUR);
  watch(now, 20 * r.MINUTE);
  assert.equal(r.left(st, now), 40 * r.MINUTE);
  const later = now + 5 * HOUR;
  watch(later, 39 * r.MINUTE);
  assert.equal(r.left(st, later), r.MINUTE);
  watch(later, r.MINUTE);
  assert.ok(r.inBreak(st, later + 6 * HOUR - 1));
  assert.equal(r.left(st, later), 0);
  assert.equal(r.watched(st, later + 1000, 1000), st.shorts);
  assert.ok(!r.inBreak(st, later + 6 * HOUR));
  assert.equal(r.left(st, later + 6 * HOUR), HOUR);
});

test('six hours without Shorts bring back the time', () => {
  const st = shorts({ watchedMs: 50 * r.MINUTE, lastSeen: now });
  assert.equal(r.left(st, now + 6 * HOUR - 1), 10 * r.MINUTE);
  assert.equal(r.left(st, now + 6 * HOUR), HOUR);
});

test('another limit and another break', () => {
  assert.equal(r.left(state(), now), 30 * r.MINUTE, 'half an hour unless chosen otherwise');
  const seen = { watchedMs: 20 * r.MINUTE, lastSeen: now };
  assert.equal(r.left(shorts(seen, { limitMin: 30 }), now), 10 * r.MINUTE);
  assert.equal(r.left(shorts(seen, { limitMin: 10 }), now), 0, 'more than the new limit was watched already');
  assert.equal(r.watched(shorts(seen, { limitMin: 10, breakHours: 2 }), now, 0).breakUntil, now + 2 * HOUR);
  assert.equal(r.left(shorts(seen, { breakHours: 1 }), now + HOUR), HOUR, 'an hour without Shorts is a whole break');
  const long = shorts({ breakUntil: now + 6 * HOUR }, { breakHours: 1, limitMin: 60 });
  assert.ok(r.inBreak(long, now), 'choosing a shorter break does not end this one');
  assert.ok(r.LIMITS.includes(r.DEFAULTS.limitMin) && r.BREAKS.includes(r.DEFAULTS.breakHours));
});

test('texts', () => {
  assert.deepEqual([1, 2, 3].map(r.hoursText), ['שעה', 'שעתיים', '3 שעות']);
  assert.deepEqual([30 * r.MINUTE, r.MINUTE + 1, r.MINUTE, 0].map(r.leftText), ['נשארו 30 דקות', 'נשארו 2 דקות', 'נשארה דקה אחרונה', 'נשארה דקה אחרונה']);
});

test('a clock moved back cannot make the break last for days', () => {
  const st = shorts({ lastSeen: now, breakUntil: now + 6 * HOUR });
  assert.ok(r.inBreak(st, now - 5000));
  assert.ok(!r.inBreak(st, now - 24 * HOUR));
});

/** Looks once a second, like content.js. */
function watch(st, seconds, page = short, from = now) {
  let stopped = null;
  let t = from;
  for (let i = 0; i <= seconds && !stopped; i++, t += 1000) {
    const seen = r.look(st, t, page);
    if (seen.shorts) st = { ...st, shorts: seen.shorts };
    stopped = seen.stop;
  }
  return { st, stopped, seconds: (t - 1000 - from) / 1000 };
}

test('watching second by second', () => {
  const half = watch(shorts(), 1800);
  assert.equal(half.stopped, null);
  assert.equal(r.left(half.st, now + 1800_000), 30 * r.MINUTE);
  assert.equal(watch(state(), 4000).seconds, 1800);
  const all = watch(shorts(), 4000);
  assert.equal(all.stopped, 'shorts');
  assert.equal(all.seconds, 3600);
  assert.equal(stop(all.st, short, now + 3601_000), 'shorts');
  assert.equal(stop(all.st, { url: `${YT}/watch?v=abc` }, now + 3601_000), null);
});

test('what does not count', () => {
  assert.equal(watch(state(), 100, { ...short, playing: false }).st.shorts.watchedMs, 0, 'paused');
  assert.equal(watch(state(), 100, { ...short, url: `${YT}/watch?v=a` }).st.shorts.watchedMs, 0, 'an ordinary video');
  assert.equal(watch(state({ army: true }), 100).st.shorts.watchedMs, 0, 'switched off');
  const first = r.look(state(), now, short);
  assert.equal(r.look(state({ shorts: first.shorts }), now + 3600_000, short).shorts.watchedMs, 0, 'the computer slept');
  assert.equal(r.look(state({ shorts: first.shorts }), now - 5000, short).shorts.watchedMs, 0, 'the clock moved back');
});

test('two windows are not counted twice', () => {
  let st = state();
  for (let t = 0; t <= 100_000; t += 500) st = { ...st, shorts: r.look(st, now + t, short).shorts };
  assert.equal(st.shorts.watchedMs, 100_000);
});

test('TikTok has no hour, and a task opens it for a while', () => {
  const page = { url: 'https://www.tiktok.com/' };
  assert.equal(stop(state(), page), 'tiktok');
  const free = state({ freeUntil: now + r.FREE_MS });
  assert.equal(stop(free, page), null);
  assert.equal(stop(free, page, now + r.FREE_MS), 'tiktok');
  assert.equal(stop({ ...free, shorts: { watchedMs: 0, lastSeen: now, breakUntil: now + 1000 } }, short), 'shorts', 'the break goes on');
});

test('off means off', () => {
  const pages = [{ url: 'https://www.tiktok.com/' }, short, { url: `${YT}/watch?v=a`, names: ['Bad'] }];
  const busy = { channels: ['Bad'], shorts: { watchedMs: 0, lastSeen: now, breakUntil: now + 6 * HOUR } };
  const hours = [{ days: [0], start: 8 * 60, end: 17 * 60 }];
  for (const off of [{ switchedOff: true }, { army: true }, { importantUntil: now + r.IMPORTANT_MS }, { hours }]) {
    for (const page of pages) assert.equal(stop(state({ ...busy, ...off }), page), null, JSON.stringify([off, page]));
  }
  for (const page of pages) assert.notEqual(stop(state(busy), page), null);
  assert.equal(r.offReason(state({ importantUntil: now + 24 * 60 * r.MINUTE }), now), null, 'the clock was moved back');
});

test('regular hours', () => {
  const at = (day, h, m = 0) => new Date(2026, 11, 27 + day, h, m);
  const day = { days: [0, 1], start: 480, end: 1020 };
  assert.ok(r.inHours(day, at(0, 8)) && r.inHours(day, at(1, 16, 59)));
  assert.ok(!r.inHours(day, at(0, 17)) && !r.inHours(day, at(0, 7, 59)) && !r.inHours(day, at(2, 9)));
  const night = { days: [6], start: 1320, end: 360 };
  assert.ok(r.inHours(night, at(6, 23)) && r.inHours(night, at(0, 5)) && !r.inHours(night, at(0, 6)) && !r.inHours(night, at(6, 5)));
  assert.ok(r.inHours({ days: [0], start: 0, end: 0 }, at(0, 23)) && !r.inHours({ days: [0], start: 0, end: 0 }, at(1, 0)));
});

test('blocked channels', () => {
  const list = ['MrBeast', '@ערוץ', 'https://www.youtube.com/@Some.One/videos'];
  assert.equal(r.blockedChannel(list, ['mrbeast', `${YT}/@other`]), 'MrBeast');
  assert.equal(r.blockedChannel(list, ['Another name', `${YT}/@MrBeast`]), 'MrBeast');
  assert.equal(r.blockedChannel(list, ['x', `${YT}/@${encodeURIComponent('ערוץ')}`]), '@ערוץ');
  assert.equal(r.blockedChannel(list, ['\u202ASome.One\u202C']), list[2]);
  assert.equal(r.blockedChannel(list, ['MrBeast 2', 'MrBeast Gaming', '']), null);
  assert.equal(r.blockedChannel([], ['']), null);
  assert.equal(stop(state({ channels: list }), { ...short, names: ['MrBeast'] }), 'channel', 'its Shorts have no hour');
  assert.deepEqual(r.addChannels(['MrBeast'], ' @mrbeast \n\nNew One\nhttps://www.youtube.com/@Abc?x=1\n@'), ['MrBeast', 'New One', '@abc']);
});

test('tasks', () => {
  const a = r.parseTask(1, ' Edit \n\n cut \n sound ');
  assert.deepEqual(a, { id: 1, title: 'Edit', steps: [{ text: 'cut', done: false }, { text: 'sound', done: false }], done: false });
  assert.equal(r.parseTask(1, ' \n '), null);
  const b = r.parseTask(2, 'Write\nplan');
  assert.equal(r.currentTask([a, b]).id, 1);
  const going = r.tick([a, b], 2, 0, true);
  assert.equal(r.currentTask(going).id, 2, 'one that was started comes first');
  const done = r.finish(going, 2);
  assert.equal(r.currentTask(done).id, 1);
  assert.equal(r.currentTask(r.finish(done, 1)), null);
  assert.equal(r.reopen(done, 2)[1].steps[0].done, false);
});

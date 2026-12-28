// The extension in a real browser, with stand-in pages at the real addresses. node test/e2e.cjs [screenshots folder]
// RED_BROWSER=msedge runs it in Edge.
const { chromium } = require('playwright');
const fs = require('fs');
const os = require('os');
const path = require('path');

const EXTENSION = path.join(__dirname, '../extension');
const OUT = process.argv[2];
const YT = 'https://www.youtube.com';
const TT = 'https://www.tiktok.com';
const MINUTE = 60_000;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const results = [];
const check = (name, ok, detail = '') => {
  results.push(!!ok);
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${ok ? '' : `  ${detail}`}`);
};

// Who made which video. "private" ones may not be embedded, so YouTube only names the channel on the page.
const OWNERS = { good1: ['Good', '@good'], bad1: ['Bad One', '@badone'], bad2: ['Bad One', '@badone'], private1: ['Bad One', '@badone'] };
const page = (url) => `<!doctype html><title>${url.pathname.startsWith('/@') ? `(3) ${url.pathname.slice(2)} name - YouTube` : 'Page'}</title>
<body style="background:#246;color:#fff;font:24px sans-serif"><h1>${url.host}${url.pathname}</h1><video id=v muted autoplay width=200></video>
<div id=owner></div><p>Suggested: <a href="/@badone">Bad One</a></p>
<script>
const c = document.createElement('canvas'); const g = c.getContext('2d'); setInterval(() => g.fillRect(Math.random()*99,0,9,9), 50);
v.srcObject = c.captureStream(); v.play();
const owners = ${JSON.stringify(OWNERS)};
function show() {
  const id = new URLSearchParams(location.search).get('v'); const o = owners[id];
  owner.innerHTML = o ? '<ytd-watch-flexy video-id="'+id+'"><ytd-video-owner-renderer><a href="/'+o[1]+'">'+o[0]+'</a></ytd-video-owner-renderer></ytd-watch-flexy>' : '';
}
window.go = (to) => { history.pushState({}, '', to); show(); }; show();
</script>`;

async function browser() {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'red-pc-'));
  const context = await chromium.launchPersistentContext(dir, {
    channel: process.env.RED_BROWSER || 'chromium', viewport: { width: 1280, height: 860 }, locale: 'he-IL',
    args: [`--disable-extensions-except=${EXTENSION}`, `--load-extension=${EXTENSION}`],
  });
  await context.route(/^https?:/, (route) => {
    const url = new URL(route.request().url());
    if (url.pathname !== '/oembed') return route.fulfill({ contentType: 'text/html; charset=utf-8', body: page(url) });
    const id = new URL(url.searchParams.get('url')).searchParams.get('v');
    const o = OWNERS[id];
    if (!o || id.startsWith('private')) return route.fulfill({ status: 401, body: 'Unauthorized' });
    return route.fulfill({ json: { author_name: o[0], author_url: `${YT}/${o[1]}` } });
  });
  const worker = context.serviceWorkers()[0] ?? (await context.waitForEvent('serviceworker'));
  const id = new URL(worker.url()).host;
  let first;
  for (let i = 0; i < 50 && !first; i++, await sleep(100)) first = context.pages().find((p) => p.url().includes('main.html?new'));
  const tab = await context.newPage();
  const b = {
    context, worker, tab, first, base: `chrome-extension://${id}/`,
    set: (v) => worker.evaluate((v) => chrome.storage.local.set(v), v),
    get: (k) => worker.evaluate(async (k) => (await chrome.storage.local.get(k))[k], k),
    red: (p = b.tab) => p.url().startsWith(`chrome-extension://${id}/red.html`),
    /** Seconds until the red screen, or null. */
    async wait(cond, secs) {
      const start = Date.now();
      while (Date.now() - start < secs * 1000) {
        if (await cond()) return (Date.now() - start) / 1000;
        await sleep(50);
      }
      return null;
    },
    says: async (text, where, p = b.tab) => (await b.wait(async () => (await p.textContent(where)) === text, 3)) !== null,
    turnsRed: (secs = 3, p = b.tab) => b.wait(() => b.red(p), secs),
    async opens(url, p = b.tab) {
      await p.goto(url, { waitUntil: 'commit' }).catch(() => {}); // the red screen may cut it short
      return (await b.turnsRed(2.5, p)) === null;
    },
    shot: (name, p = b.tab) => OUT && p.screenshot({ path: path.join(OUT, `${name}.png`), fullPage: true }),
    async close() {
      await context.close();
      fs.rmSync(dir, { recursive: true, force: true });
    },
  };
  return b;
}

const FULL = { watchedMs: 0, lastSeen: 0, breakUntil: 0 };
const nearly = (secs, limit = 30) => ({ watchedMs: limit * MINUTE - secs * 1000, lastSeen: Date.now(), breakUntil: 0 });
const inBreak = () => ({ watchedMs: 0, lastSeen: Date.now(), breakUntil: Date.now() + 360 * MINUTE });

async function hour() {
  const b = await browser();
  const { tab } = b;
  check('the settings open by themselves after the installation', b.first && (await b.says('פועל', '#status', b.first)), b.first?.url());
  check('Shorts are open during the hour', await b.opens(`${YT}/shorts/good1`));
  await sleep(3000);
  const one = (await b.get('shorts')).watchedMs;
  check('the time is counted', one > 3500 && one < 7500, one);
  await tab.evaluate(() => v.pause());
  await sleep(1200);
  const paused = (await b.get('shorts')).watchedMs;
  await sleep(3500);
  check('a paused Short is not counted', (await b.get('shorts')).watchedMs === paused);
  await tab.evaluate(() => { v.play(); go('/watch?v=good1'); });
  await sleep(1000);
  const video = (await b.get('shorts')).watchedMs;
  await sleep(2500);
  check('an ordinary video is not counted', (await b.get('shorts')).watchedMs === video);

  await b.set({ shorts: nearly(4) });
  await tab.evaluate(() => go('/shorts/good1'));
  const took = await b.turnsRed(12);
  check('the red screen comes when the hour is over', took > 3 && took < 6.5, took);
  const minutes = ((await b.get('shorts')).breakUntil - Date.now()) / MINUTE;
  check('the break is six hours', minutes > 359.5 && minutes <= 360, minutes);
  await sleep(300);
  const until = new Date((await b.get('shorts')).breakUntil).toTimeString().slice(0, 5);
  check('it says until when', await b.says(`נגמר הזמן של שורטס. הפסקה עד ${until}.`, '#reason'));
  await b.shot('red-break');
  check('Shorts are stopped at once during the break', !(await b.opens(`${YT}/shorts/good1`)));
  check('an ordinary video is open during the break', await b.opens(`${YT}/watch?v=good1`));
  await tab.evaluate(() => go('/shorts/good1'));
  check('a click from YouTube to Shorts is stopped too', (await b.turnsRed()) !== null);
  await tab.goBack().catch(() => {});
  await sleep(1500);
  check('the back button leaves the red screen', !b.red(), tab.url());

  await b.opens(`${YT}/shorts/good1`);
  await tab.click('#important');
  check('"something important" goes back to the same Short', (await b.wait(() => tab.url() === `${YT}/shorts/good1`, 2)) !== null, tab.url());
  await sleep(2000);
  check('and it stays open', !b.red());
  check('everything is open, TikTok too', await b.opens(TT));
  const left = ((await b.get('importantUntil')) - Date.now()) / MINUTE;
  check('for an hour', left > 59 && left <= 60, left);
  await b.set({ importantUntil: Date.now() + 1500 });
  check('and TikTok is stopped again when the hour is over', (await b.turnsRed(4)) > 0.5);

  await b.opens(`${YT}/shorts/good1`);
  await b.set({ shorts: { ...inBreak(), breakUntil: Date.now() - 1 } });
  await sleep(5500);
  check('after the break nothing starts playing by itself', b.red() && (await tab.isVisible('#back')) && !(await tab.isVisible('#important')));
  await b.shot('red-over');
  await tab.click('#back');
  await sleep(2500);
  check('Shorts are open again after the break', !b.red());
  check('with a full hour', (await b.get('shorts')).watchedMs < 5000);
  await b.close();
}

async function tiktokAndTasks() {
  const b = await browser();
  let { tab } = b;
  /** The red screen's tab gives way to an empty one. The next checks go on in a tab of their own. */
  const leaves = async (name, how) => {
    const tabs = () => b.worker.evaluate(async () => (await chrome.tabs.query({})).map((t) => ({ url: t.pendingUrl || t.url || '', active: t.active })));
    const before = (await tabs()).length;
    await how();
    const gone = await b.wait(() => tab.isClosed(), 3);
    const after = await tabs();
    check(name, gone !== null && after.length === before && !after.some((t) => /red\.html|tiktok|youtube/.test(t.url)), JSON.stringify(after));
    b.tab = tab = await b.context.newPage();
  };
  await tab.goto(TT, { waitUntil: 'commit' }).catch(() => {});
  const took = await b.turnsRed();
  check('TikTok is stopped at once', took !== null && took < 1.5, took);
  check('TikTok\'s page in the store for the phone', !(await b.opens('https://play.google.com/store/apps/details?id=com.zhiliaoapp.musically')));
  check('TikTok\'s page in the Windows store', !(await b.opens('https://apps.microsoft.com/detail/9NH2GPH4JZS4')));
  for (const url of [`${TT}/tiktokstudio/upload`, `${TT}/v2/auth/authorize?x=1`, 'https://play.google.com/store/apps/details?id=com.whatsapp', 'https://web.whatsapp.com/', 'https://studio.youtube.com/', `${YT}/`]) {
    check(`never stopped: ${url}`, await b.opens(url));
  }

  await b.opens(TT);
  await tab.click('#done');
  check('nothing is added from an empty box', (await b.get('tasks')) === undefined);
  await tab.fill('#newTask', 'לערוך את הסרטון\nלחתוך\nמוזיקה');
  await tab.click('#done');
  await tab.waitForSelector('.step');
  check('a task can be added on the red screen', (await tab.textContent('#title')) === 'לערוך את הסרטון' && (await tab.locator('.step').count()) === 2);
  await tab.click('.step input');
  await sleep(300);
  await b.shot('red-task');
  await leaves('leaving opens an empty tab', () => tab.click('#exit'));
  await b.opens(TT);
  check('the task is where it was, with no penalty', (await b.says('ממשיכים מאיפה שעצרת', '#label')) && (await tab.isChecked('.step >> nth=0 >> input')) && !(await tab.isChecked('.step >> nth=1 >> input')));
  await tab.click('#done');
  check('finishing it opens TikTok', (await b.wait(() => tab.url().startsWith(TT), 2)) !== null, tab.url());
  await sleep(1500);
  const free = ((await b.get('freeUntil')) - Date.now()) / MINUTE;
  check('for 15 minutes', !b.red() && free > 14 && free <= 15, free);
  await b.set({ shorts: inBreak(), tasks: [{ id: 5, title: 'x', steps: [], done: false }] });
  check('but not Shorts in a break', !(await b.opens(`${YT}/shorts/good1`)));
  await leaves('finishing a task there does not go back to Shorts', () => tab.click('#done'));
  await b.opens(TT);
  await b.set({ freeUntil: Date.now() + 1000 });
  check('TikTok is stopped again after the 15 minutes', (await b.turnsRed(4)) > 0.3);

  // Rule 7: trouble leaves the page open.
  await b.worker.evaluate(() => { chrome.storage.local.get = () => Promise.reject(new Error('broken on purpose')); });
  check('if the extension breaks, everything is open', await b.opens(TT));
  await b.close();
}

async function channels() {
  const b = await browser();
  const { tab } = b;
  await b.set({ channels: ['Bad One'] });
  check('a blocked channel\'s video', !(await b.opens(`${YT}/watch?v=bad1`)));
  check('it says which channel', await b.says('חסמת את הערוץ Bad One. קודם המשימה.', '#reason'));
  check('another channel\'s video that suggests it', await b.opens(`${YT}/watch?v=good1`));
  await tab.evaluate(() => go('/watch?v=bad2'));
  check('a click from there to a blocked video', (await b.turnsRed()) !== null);
  check('a video that may not be embedded', !(await b.opens(`${YT}/watch?v=private1`)));
  check('its Shorts, without an hour', !(await b.opens(`${YT}/shorts/bad1`)));
  check('other Shorts are open', await b.opens(`${YT}/shorts/good1`));
  await b.set({ channels: ['https://www.youtube.com/@badone'] });
  check('blocked by a link', !(await b.opens(`${YT}/watch?v=bad1`)));
  check('its page', !(await b.opens(`${YT}/@badone/videos`)));
  check('another channel\'s page', await b.opens(`${YT}/@good`));
  await b.set({ channels: ['good name'] });
  check('a channel\'s page by its name, blocked while it is open', (await b.turnsRed()) !== null);
  await b.set({ channels: [] });
  await sleep(300);
  check('unblocked, the red screen lets go', await tab.isVisible('#back'));

  // Two windows with Shorts at the same time.
  await b.set({ shorts: FULL });
  await b.opens(`${YT}/shorts/good1`);
  const other = await b.context.newPage();
  await b.opens(`${YT}/shorts/good1`, other);
  const before = await b.get('shorts');
  await sleep(4000);
  const after = await b.get('shorts');
  const counted = after.watchedMs - before.watchedMs;
  check('two tabs with Shorts are not counted twice', counted < 5000, counted);
  await b.close();
}

async function settings() {
  const b = await browser();
  const { tab } = b;
  await tab.setViewportSize({ width: 380, height: 700 });
  await tab.goto(`${b.base}main.html?popup`);
  const other = await b.context.newPage();
  await sleep(300);
  check('says how much is left', await b.says('טיקטוק נעצר מיד.\nשורטס: נשארו 30 דקות, ואז הפסקה של 6 שעות.', '#detail'));
  await tab.selectOption('#limitMin', '10');
  await tab.selectOption('#breakHours', '2');
  check('another limit and break can be chosen', await b.says('טיקטוק נעצר מיד.\nשורטס: נשארו 10 דקות, ואז הפסקה של שעתיים.', '#detail'));
  await tab.reload();
  check('and they are kept', await b.says('טיקטוק נעצר מיד.\nשורטס: נשארו 10 דקות, ואז הפסקה של שעתיים.', '#detail') && (await tab.inputValue('#limitMin')) === '10');
  await b.set({ shorts: nearly(3, 10) });
  await b.opens(`${YT}/shorts/good1`, other);
  const took = await b.turnsRed(8, other);
  const pause = ((await b.get('shorts')).breakUntil - Date.now()) / MINUTE;
  check('Shorts stop by the chosen limit, for the chosen break', took !== null && pause > 119 && pause <= 120, `${took} ${pause}`);
  await b.set({ shorts: { watchedMs: 20 * MINUTE, lastSeen: Date.now(), breakUntil: 0 }, limitMin: 45 });
  await b.opens(`${YT}/shorts/good1`, other);
  await tab.selectOption('#limitMin', '15');
  check('a limit below what was watched stops at once', (await b.turnsRed(3, other)) !== null);
  await b.set({ shorts: FULL });
  await tab.selectOption('#limitMin', '30');
  await b.shot('popup-on');
  await tab.click('#power');
  await sleep(200);
  check('the off button', (await b.says('כבוי', '#status')) && (await b.opens(TT, other)));
  await b.shot('popup-off');
  await tab.click('#power');
  check('and on again, TikTok is stopped at once', (await b.turnsRed(3, other)) !== null);
  await tab.click('#army');
  await sleep(200);
  check('army mode', (await b.says('מצב צבא', '#status')) && (await b.opens(TT, other)));
  await tab.click('#army');
  check('army mode off', (await b.turnsRed(3, other)) !== null);

  const day = new Date().getDay();
  await tab.click('[data-opens=hoursForm]');
  await tab.click('#hoursForm button >> nth=0');
  check('hours need a day', (await b.get('hours')) === undefined && (await tab.isVisible('#hoursForm')));
  await tab.check(`#days input[value="${day}"]`);
  await tab.fill('#from', '00:00');
  await tab.fill('#to', '00:00');
  await tab.click('#hoursForm button >> nth=0');
  await sleep(300);
  check('regular hours', (await b.says('כבוי לפי השעות', '#status')) && (await b.opens(TT, other)));
  await b.shot('popup-hours');
  await tab.click('#hours button');
  check('regular hours are deleted', (await b.turnsRed(3, other)) !== null);

  await tab.click('[data-opens=channelForm]');
  await tab.fill('#channelText', 'MrBeast\nhttps://www.youtube.com/@BadOne');
  await tab.click('#channelForm button >> nth=0');
  await sleep(200);
  check('channels are added', JSON.stringify(await b.get('channels')) === '["MrBeast","@badone"]', JSON.stringify(await b.get('channels')));
  await tab.click('#channels button >> nth=0');
  await sleep(200);
  check('a channel is deleted', JSON.stringify(await b.get('channels')) === '["@badone"]');
  await tab.click('[data-opens=taskForm]');
  await tab.fill('#taskText', '<b>Edit</b>\ncut');
  await tab.click('#taskForm button >> nth=0');
  await sleep(200);
  check('a task is added, as plain text', (await tab.textContent('#tasks .item div')).startsWith('<b>Edit</b>'));
  await b.shot('popup-filled');
  await tab.click('#tasks button >> nth=0');
  await sleep(200);
  check('a task can be ticked and done again', (await b.get('tasks'))[0].done && (await b.says('לעשות שוב', '#tasks button >> nth=0')));
  await tab.click('#tasks button >> nth=1');
  await sleep(200);
  check('a task is deleted', (await b.get('tasks')).length === 0);
  await b.set({ importantUntil: Date.now() + MINUTE });
  await sleep(200);
  await tab.click('#resume');
  await sleep(200);
  check('"start now" ends the pause', (await b.says('פועל', '#status')));
  await tab.setViewportSize({ width: 1100, height: 900 });
  await tab.goto(`${b.base}main.html?new`);
  await sleep(300);
  await b.shot('main-new');
  await b.close();
}

(async () => {
  if (OUT) fs.mkdirSync(OUT, { recursive: true });
  await Promise.all([hour, tiktokAndTasks, channels, settings].map((part) => part().catch((e) => check(`${part.name} ran to the end`, false, e.message))));
  const failed = results.filter((ok) => !ok).length;
  console.log(`\n${results.length - failed} of ${results.length} passed`);
  process.exit(failed ? 1 : 0);
})();

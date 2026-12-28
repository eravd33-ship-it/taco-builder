// Runs in YouTube, TikTok and the stores. Says what is on the screen and goes to the red screen when told to.
// It decides nothing by itself, so if the rest of the extension is broken or gone, the page simply stays open.
(() => {
  const TICK_MS = 250;
  const LOOK_MS = 1000;
  const youtube = location.hostname.endsWith('youtube.com');
  const owners = new Map(); // video → names of its channel, or null if YouTube would not say
  let channels = [];
  let last = '';
  let lookedAt = 0;
  let again = true;
  let busy = false;

  /** The names of the channel this page belongs to. Only asked for when there are blocked channels. */
  function names() {
    if (!youtube || !channels.length) return [];
    const video = /^\/(?:shorts|live)\/([\w-]+)/.exec(location.pathname)?.[1] ?? (location.pathname === '/watch' && new URLSearchParams(location.search).get('v'));
    if (video) {
      if (!owners.has(video)) askOwner(video);
      return owners.get(video) ?? ownerOnPage(video);
    }
    const page = /^\/(?:@|c\/|user\/)([^/]+)/.exec(location.pathname);
    if (!page) return [];
    let handle = page[1];
    try {
      handle = decodeURIComponent(handle);
    } catch {}
    return [handle, document.title.replace(/^\(\d+\)\s*/, '').replace(/ - YouTube$/, '')];
  }

  /** YouTube's own description of the video. It does not depend on the language or on how the page is built. */
  async function askOwner(video) {
    owners.set(video, []);
    try {
      const r = await fetch(`/oembed?format=json&url=${encodeURIComponent(`https://www.youtube.com/watch?v=${video}`)}`);
      const { author_name: name, author_url: url } = await r.json();
      owners.set(video, [name, url]);
    } catch {
      owners.set(video, null);
    }
  }

  /** For videos that may not be embedded, YouTube only says it on the page. */
  function ownerOnPage(video) {
    const box = document.querySelector(`ytd-watch-flexy[video-id="${video}"] ytd-video-owner-renderer`)
      ?? (location.pathname.startsWith('/shorts/') ? document.querySelector('ytd-reel-video-renderer[is-active]') : null);
    return [...(box?.querySelectorAll('a[href^="/@"]') ?? [])].flatMap((a) => [a.textContent, `https://www.youtube.com${a.getAttribute('href')}`]);
  }

  function playing() {
    const videos = [...document.querySelectorAll('video')];
    return !videos.length || videos.some((v) => !v.paused);
  }

  async function look() {
    if (busy || document.hidden) return;
    const page = { type: 'look', url: location.href, names: names() };
    const now = `${page.url}\n${page.names.join('\n')}`;
    if (now === last && (!again || Date.now() - lookedAt < LOOK_MS)) return;
    busy = true;
    last = now;
    lookedAt = Date.now();
    try {
      const reply = await chrome.runtime.sendMessage({ ...page, playing: playing() });
      again = reply?.again ?? false;
      if (reply?.stop && location.href === page.url) {
        const why = encodeURIComponent(JSON.stringify({ url: page.url, stop: reply.stop, channel: reply.channel }));
        location.replace(`${chrome.runtime.getURL('red.html')}#${why}`);
      }
    } catch {
      if (!chrome.runtime?.id) clearInterval(timer); // The extension was removed or updated.
    } finally {
      busy = false;
    }
  }

  function changed() {
    last = '';
    look();
  }

  const timer = setInterval(look, TICK_MS);
  document.addEventListener('visibilitychange', changed);
  chrome.storage.local.get({ channels: [] }).then((s) => {
    channels = s.channels;
    look();
  });
  chrome.storage.onChanged.addListener((c) => {
    if (c.channels) channels = c.channels.newValue ?? [];
    if (Object.keys(c).some((k) => k !== 'shorts')) changed();
  });
  look();
})();

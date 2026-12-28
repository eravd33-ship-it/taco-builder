import { look } from './rules.js';
import { load, save } from './store.js';

// One look at a time, so that two windows with Shorts do not count the same second twice.
let queue = Promise.resolve();

async function answer(page) {
  const { shorts, ...reply } = look(await load(), Date.now(), page);
  if (shorts) await save({ shorts });
  return reply;
}

chrome.runtime.onMessage.addListener((message, sender, reply) => {
  if (message?.type !== 'look') return false;
  queue = queue.then(() => answer(message)).then(reply, (e) => {
    console.error(e);
    reply(null); // Trouble here must leave the page open.
  });
  return true;
});

chrome.runtime.onInstalled.addListener(({ reason }) => {
  if (reason === 'install') chrome.tabs.create({ url: chrome.runtime.getURL('main.html?new') });
});

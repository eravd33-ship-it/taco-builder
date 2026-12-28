import { DEFAULTS } from './rules.js';

// Every value has its own key. "shorts" is written only by background.js, the others only by the pages.
export const load = () => chrome.storage.local.get(DEFAULTS);
export const save = (values) => chrome.storage.local.set(values);

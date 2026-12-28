import { FREE_MS, IMPORTANT_MS, clock, currentTask, finish, inBreak, kindOf, offReason, parseTask, started, tick } from './rules.js';
import { load, save } from './store.js';

const $ = (id) => document.getElementById(id);
const why = read();

/** What was stopped, from the address of this page. Only a page of the sites we watch may be gone back to. */
function read() {
  try {
    const w = JSON.parse(decodeURIComponent(location.hash.slice(1)));
    const youtube = /^https:\/\/(www|m)\.youtube\.com\//.test(w.url);
    return youtube || kindOf(w.url) ? w : {};
  } catch {
    return {};
  }
}

const back = () => location.replace(why.url ?? 'https://www.youtube.com/');

/** An ordinary new tab in place of this one. First the new one, so that the window does not close with its last tab. */
async function exit() {
  const { id, index } = await chrome.tabs.getCurrent();
  await chrome.tabs.create({ index });
  await chrome.tabs.remove(id);
}

// First, so that they work even if something below fails.
$('exit').onclick = exit;
$('back').onclick = back;
$('important').onclick = async () => {
  try {
    await save({ importantUntil: Date.now() + IMPORTANT_MS });
  } finally {
    back();
  }
};

function reason(st) {
  switch (why.stop) {
    case 'tiktok': return 'לפני טיקטוק, קודם המשימה.';
    case 'store': return 'עמדת להוריד את טיקטוק. קודם המשימה.';
    case 'channel': return `חסמת את הערוץ ${why.channel}. קודם המשימה.`;
    default: return `נגמרה השעה של שורטס. הפסקה עד ${clock(st.shorts.breakUntil)}.`;
  }
}

/** Not needed any more: the break is over, or it was switched off elsewhere. Going back by itself would start a video. */
function isOver(st) {
  const now = Date.now();
  const shorts = why.stop === 'shorts' || !why.stop;
  if (offReason(st, now, shorts) !== null) return true;
  return shorts ? !inBreak(st.shorts, now) : why.stop === 'channel' && !st.channels.includes(why.channel);
}

async function render() {
  const st = await load();
  const over = isOver(st);
  $('stopped').hidden = over;
  $('back').hidden = !over;
  $('heading').textContent = over ? 'אפשר להמשיך' : 'רגע, עצור';
  $('reason').textContent = over ? 'המסך האדום לא פעיל עכשיו.' : reason(st);
  $('exit').textContent = over ? 'יציאה' : 'יציאה, המשימה נשמרת';

  const task = currentTask(st.tasks);
  $('newTask').hidden = task !== null;
  $('label').textContent = !task ? 'אין משימות ברשימה' : started(task) ? 'ממשיכים מאיפה שעצרת' : 'המשימה שלך';
  $('title').textContent = task?.title ?? 'מה הדבר האחד שכדאי לעשות עכשיו?';
  $('done').textContent = task ? 'סיימתי את המשימה' : 'הוסף משימה';
  $('steps').replaceChildren(...(task?.steps ?? []).map((step, i) => {
    const row = document.createElement('label');
    const box = document.createElement('input');
    const text = document.createElement('span');
    row.className = 'step';
    box.type = 'checkbox';
    box.checked = step.done;
    box.onchange = async () => save({ tasks: tick((await load()).tasks, task.id, i, box.checked) });
    text.textContent = step.text;
    text.dir = 'auto';
    row.append(box, text);
    return row;
  }));
  $('done').onclick = async () => {
    const { tasks } = await load();
    if (!task) {
      const added = parseTask(Date.now(), $('newTask').value);
      if (!added) return $('newTask').focus();
      return save({ tasks: [...tasks, added] });
    }
    await save({ tasks: finish(tasks, task.id), freeUntil: Date.now() + FREE_MS });
    // Shorts stay closed until the break is over, so there is nothing to go back to.
    if (why.stop === 'shorts') exit();
    else back();
  };
}

chrome.storage.onChanged.addListener((c) => {
  if (Object.keys(c).some((k) => k !== 'shorts')) render();
});
setInterval(async () => {
  if (isOver(await load()) !== $('stopped').hidden) render();
}, 5000);
render();

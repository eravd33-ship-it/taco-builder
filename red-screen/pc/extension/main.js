import { BREAKS, LIMITS, addChannels, clock, finish, hoursText, inBreak, left, leftText, minutes, offReason, parseTask, reopen } from './rules.js';
import { load, save } from './store.js';

const $ = (id) => document.getElementById(id);
const DAYS = ['א׳', 'ב׳', 'ג׳', 'ד׳', 'ה׳', 'ו׳', 'שבת'];

document.body.classList.toggle('popup', location.search === '?popup');
$('welcome').hidden = location.search !== '?new';

/** Changes one value, starting from what is saved now and not from what this page showed. */
const change = async (key, how) => save({ [key]: how((await load())[key]) });
const resume = () => save({ importantUntil: 0, freeUntil: 0 });

$('power').onclick = async () => {
  const on = !(await load()).switchedOff;
  await save({ switchedOff: on });
  if (!on) await resume();
};
$('army').onclick = async () => {
  const on = !(await load()).army;
  await save({ army: on });
  if (!on) await resume(); // Coming back from the army means "on", not "still paused from before".
};
$('resume').onclick = resume;

/** A list to choose a number from. */
function choice(key, numbers, text) {
  $(key).append(...numbers.map((n) => new Option(text(n), n)));
  $(key).onchange = () => save({ [key]: Number($(key).value) });
}
choice('limitMin', LIMITS, (n) => `${n} דקות`);
choice('breakHours', BREAKS, hoursText);

$('days').append(...DAYS.map((name, day) => {
  const label = document.createElement('label');
  const box = document.createElement('input');
  box.type = 'checkbox';
  box.value = day;
  label.append(box, `יום ${name}`);
  return label;
}));

/** Opens and closes a form, and gives its content to [submit], which returns false if something is missing. */
function form(id, submit) {
  const f = $(id);
  const button = document.querySelector(`[data-opens="${id}"]`);
  const open = (on) => {
    f.hidden = !on;
    button.hidden = on;
    if (on) f.querySelector('textarea, input').focus();
  };
  button.onclick = () => open(true);
  f.onreset = () => open(false);
  f.onsubmit = async (e) => {
    e.preventDefault();
    if ((await submit()) !== false) f.reset();
  };
}

const time = (id) => $(id).value.split(':').reduce((h, m) => h * 60 + Number(m), 0);
form('hoursForm', () => {
  const days = [...$('days').querySelectorAll(':checked')].map((b) => Number(b.value));
  if (!days.length) return false;
  return change('hours', (all) => [...all, { days, start: time('from'), end: time('to') }]);
});
form('channelForm', () => change('channels', (all) => addChannels(all, $('channelText').value)));
form('taskForm', () => {
  const task = parseTask(Date.now(), $('taskText').value);
  return task ? change('tasks', (all) => [...all, task]) : false;
});

function item(title, detail, buttons, done = false) {
  const row = document.createElement('div');
  const text = document.createElement('div');
  row.className = done ? 'card item done' : 'card item';
  text.dir = 'auto';
  text.textContent = title;
  if (detail) {
    const small = document.createElement('small');
    small.dir = 'rtl';
    small.textContent = detail;
    text.append(small);
  }
  row.append(text, ...buttons.map(([label, click]) => {
    const b = document.createElement('button');
    b.textContent = label;
    b.onclick = click;
    return b;
  }));
  return row;
}

function status(st, now) {
  const stops = st.channels.length ? 'טיקטוק והערוצים שחסמת נעצרים מיד.' : 'טיקטוק נעצר מיד.';
  const shorts = inBreak(st, now)
    ? `שורטס בהפסקה עד ${clock(st.shorts.breakUntil)}.`
    : `שורטס: ${leftText(left(st, now))}, ואז הפסקה של ${hoursText(st.breakHours)}.`;
  switch (offReason(st, now)) {
    case 'SWITCHED_OFF': return ['כבוי', 'התוסף לא יעשה כלום עד שתדליק אותו.', true];
    case 'ARMY': return ['מצב צבא', 'התוסף כבוי עד שתדליק אותו.', true];
    case 'HOURS': return ['כבוי לפי השעות', 'חוזר לפעול לבד בסוף השעות שקבעת.', true];
    case 'IMPORTANT': return [`מושהה עד ${clock(st.importantUntil)}`, 'לחצת "משהו חשוב".', true];
    case 'TASK_DONE': return [`פתוח עד ${clock(st.freeUntil)}`, `סיימת משימה. תיהנה.\n${shorts}`, false];
    default: return ['פועל', `${stops}\n${shorts}`, false];
  }
}

function renderStatus(st) {
  const now = Date.now();
  const [title, detail, off] = status(st, now);
  $('status').textContent = title;
  $('status').className = off ? 'off' : '';
  $('detail').textContent = detail;
  $('resume').hidden = !['IMPORTANT', 'TASK_DONE'].includes(offReason(st, now));
}

function render(st) {
  renderStatus(st);
  $('power').textContent = st.switchedOff ? 'הדלק את מסך אדום' : 'כבה את מסך אדום';
  for (const key of ['limitMin', 'breakHours']) $(key).value = st[key];
  $('army').textContent = st.army ? 'כבה מצב צבא' : 'הפעל מצב צבא';
  $('army').className = st.army ? 'on' : '';
  $('armyHint').textContent = st.army ? 'התוסף כבוי. לחץ כדי להדליק אותו.' : 'מכבה את התוסף לגמרי, עד שתדליק אותו בעצמך.';

  const without = (key, index) => () => change(key, (all) => all.filter((_, i) => i !== index));
  $('hours').replaceChildren(...st.hours.map((h, i) => item(
    h.days.length === 7 ? 'כל יום' : `ימים ${h.days.map((d) => DAYS[d]).join(', ')}`,
    `${minutes(h.start)} עד ${minutes(h.end)}`,
    [['מחק', without('hours', i)]],
  )));
  $('channels').replaceChildren(...st.channels.map((c, i) => item(c, '', [['מחק', without('channels', i)]])));
  $('tasks').replaceChildren(...[...st.tasks].sort((a, b) => a.done - b.done).map((t) => item(
    t.done ? `✓ ${t.title}` : t.title,
    !t.done && t.steps.length ? `${t.steps.filter((s) => s.done).length} מתוך ${t.steps.length} שלבים` : '',
    [
      t.done ? ['לעשות שוב', () => change('tasks', (all) => reopen(all, t.id))] : ['סיימתי', () => change('tasks', (all) => finish(all, t.id))],
      ['מחק', () => change('tasks', (all) => all.filter((x) => x.id !== t.id))],
    ],
    t.done,
  )));
}

const refresh = async () => render(await load());
chrome.storage.onChanged.addListener(async (c) => {
  if (Object.keys(c).some((k) => k !== 'shorts')) refresh();
  else renderStatus(await load());
});
setInterval(async () => renderStatus(await load()), 5000);
refresh();

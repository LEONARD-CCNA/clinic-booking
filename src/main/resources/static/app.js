'use strict';
const $ = id => document.getElementById(id);
const state = { today: null, from: null, doctor: null, slot: null, last: null };

async function call(path, body) {
  const r = await fetch('/api' + path, body === undefined ? {} : {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
  });
  const answer = r.headers.get('content-type')?.includes('json') ? await r.json() : {};
  if (!r.ok) {
    const fields = (answer.fields || []).map(f => `${f.field} ${f.problem}`).join(', ');
    throw new Error((answer.detail || 'Something went wrong. Please try again.') + (fields ? ` (${fields})` : ''));
  }
  return answer;
}

/** Makes an element. Text always goes in as text, never as HTML. */
function el(tag, text, props = {}) {
  const e = Object.assign(document.createElement(tag), props);
  e.append(...[text].flat());
  return e;
}

// Times arrive with the clinic's own offset, so read them as written: the patient's phone may be set to another zone.
const wall = iso => new Date(iso.slice(0, 16) + 'Z');
const show = (date, options) => new Intl.DateTimeFormat('en-GB', { timeZone: 'UTC', ...options }).format(date);
const dayName = iso => show(wall(iso), { weekday: 'long', day: 'numeric', month: 'long' });
const time = iso => iso.slice(11, 16);
const addDays = (day, n) => { const d = new Date(day + 'T00:00Z'); d.setUTCDate(d.getUTCDate() + n); return d.toISOString().slice(0, 10); };

function fail(e) {
  $('error').textContent = e.message;
  $('error').hidden = false;
  $('error').scrollIntoView({ block: 'nearest' });
}
const run = f => async event => {
  event?.preventDefault();
  $('error').hidden = true;
  try { await f(event); } catch (e) { fail(e); }
};

async function loadDoctors() {
  const doctors = await call('/doctors');
  $('doctors').replaceChildren(...doctors.map(d => {
    const b = el('button', [d.name, el('span', d.speciality)], { type: 'button' });
    b.setAttribute('aria-pressed', 'false');
    b.onclick = run(async () => {
      state.doctor = d;
      for (const other of $('doctors').children) other.setAttribute('aria-pressed', String(other === b));
      await loadDays();
    });
    return b;
  }));
  if (!doctors.length) $('doctors').append(el('p', 'No doctors have been added yet.', { className: 'quiet' }));
}

async function loadDays() {
  pick(null);
  $('range').textContent = `${show(new Date(state.from + 'T00:00Z'), { day: 'numeric', month: 'short' })} to ${show(new Date(addDays(state.from, 6) + 'T00:00Z'), { day: 'numeric', month: 'short' })}`;
  $('earlier').disabled = state.from <= state.today;
  $('later').disabled = addDays(state.from, 7) > state.last;
  if (!state.doctor) return;
  const slots = await call(`/doctors/${state.doctor.id}/slots?from=${state.from}&days=7`);
  const days = Map.groupBy ? Map.groupBy(slots, s => s.startsAt.slice(0, 10)) : slots.reduce((m, s) => m.set(s.startsAt.slice(0, 10), [...(m.get(s.startsAt.slice(0, 10)) || []), s]), new Map());
  $('days').replaceChildren(...[...days.values()].map(list => el('div', [
    el('h3', dayName(list[0].startsAt)),
    el('div', list.map(s => {
      const b = el('button', time(s.startsAt), { type: 'button', onclick: () => pick(s, b) });
      b.setAttribute('aria-pressed', 'false');
      return b;
    }), { className: 'times' }),
  ], { className: 'day' })));
  if (!slots.length) $('days').append(el('p', 'Nothing is open this week. Try later.', { className: 'quiet' }));
}

function pick(slot, button) {
  state.slot = slot;
  for (const b of $('days').querySelectorAll('button')) b.setAttribute('aria-pressed', String(b === button));
  $('chosen').textContent = slot ? `${state.doctor.name}, ${dayName(slot.startsAt)} at ${time(slot.startsAt)}` : 'No time chosen yet.';
  $('submit').disabled = !slot;
}

function appointment(a, heading) {
  const cancel = el('button', 'Cancel this appointment', { type: 'button' });
  cancel.onclick = run(async () => appointment(await call(`/appointments/${a.reference}/cancel`, {}), 'Cancelled'));
  $('done').replaceChildren(el('h2', heading), el('p', `${a.patientName} with ${a.doctor}, ${dayName(a.startsAt)}, ${time(a.startsAt)} to ${time(a.endsAt)}`),
    el('p', a.reference, { className: 'reference' }),
    ...(a.status === 'BOOKED' ? [el('p', 'Keep this reference. You need it to change or cancel.', { className: 'quiet' }), cancel] : []));
  $('done').hidden = false;
  $('done').scrollIntoView({ block: 'center' });
}

$('book').onsubmit = run(async () => {
  const f = Object.fromEntries(new FormData($('book')));
  try {
    const a = await call('/appointments', { doctorId: state.doctor.id, startsAt: state.slot.startsAt, ...f });
    $('book').reset();
    appointment(a, 'Booked');
  } finally {
    await loadDays(); // whether it worked or someone else was quicker, the open times have changed
  }
});
$('find').onsubmit = run(async () => {
  const a = await call('/appointments/' + encodeURIComponent(new FormData($('find')).get('reference').trim()));
  appointment(a, { BOOKED: 'Your appointment', CANCELLED: 'Cancelled', ATTENDED: 'Attended', NO_SHOW: 'Missed' }[a.status]);
});
$('earlier').onclick = run(async () => { state.from = addDays(state.from, -7); await loadDays(); });
$('later').onclick = run(async () => { state.from = addDays(state.from, 7); await loadDays(); });

run(async () => {
  const c = await call('/clinic');
  $('clinic').textContent = c.name;
  document.title = 'Book at ' + c.name;
  state.today = state.from = c.today;
  state.last = addDays(c.today, c.daysAhead);
  await loadDoctors();
  await loadDays();
})();

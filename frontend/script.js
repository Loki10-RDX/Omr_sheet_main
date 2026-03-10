/* ══════════════════════════════════════════════════════════════
   OMR Scanner Pro — Frontend JavaScript
   Full API integration, drag-drop, result rendering, toasts
   ══════════════════════════════════════════════════════════════ */

const API = 'http://localhost:8081/api';
let currentResult = null;   // Last analysis result (for export)

/* ─────────────────────────────────────────────────────────────
   TAB NAVIGATION
───────────────────────────────────────────────────────────── */
document.querySelectorAll('.nav-tab').forEach(tab => {
  tab.addEventListener('click', () => {
    const target = tab.dataset.tab;
    document.querySelectorAll('.nav-tab').forEach(t => t.classList.remove('active'));
    document.querySelectorAll('.tab-panel').forEach(p => p.classList.remove('active'));
    tab.classList.add('active');
    document.getElementById(`panel-${target}`).classList.add('active');

    if (target === 'answerkey') loadExamList();
  });
});

/* ─────────────────────────────────────────────────────────────
   RADIO — answer key mode
───────────────────────────────────────────────────────────── */
document.querySelectorAll('input[name="keyMode"]').forEach(r => {
  r.addEventListener('change', () => {
    const mode = r.value;
    document.getElementById('manualKeySection').classList.toggle('hidden', mode !== 'manual');
    document.getElementById('savedKeySection').classList.toggle('hidden', mode !== 'saved');
    document.getElementById('noKeySection').classList.toggle('hidden', mode !== 'none');
  });
});

/* ─────────────────────────────────────────────────────────────
   DRAG & DROP — OMR image upload
───────────────────────────────────────────────────────────── */
const dropZone    = document.getElementById('dropZone');
const omrInput    = document.getElementById('omrInput');
const dropInner   = document.getElementById('dropZoneInner');
const omrPreview  = document.getElementById('omrPreview');

dropZone.addEventListener('dragover', e => { e.preventDefault(); dropZone.classList.add('drag-over'); });
dropZone.addEventListener('dragleave', () => dropZone.classList.remove('drag-over'));
dropZone.addEventListener('drop', e => {
  e.preventDefault(); dropZone.classList.remove('drag-over');
  const file = e.dataTransfer.files[0];
  if (file && file.type.startsWith('image/')) setImageFile(file);
  else toast('Please drop an image file.', 'error');
});
dropZone.addEventListener('click', (e) => {
  if (e.target === dropZone || e.target === dropInner) omrInput.click();
});
omrInput.addEventListener('change', e => { if (e.target.files[0]) setImageFile(e.target.files[0]); });

function setImageFile(file) {
  const reader = new FileReader();
  reader.onload = ev => {
    omrPreview.src = ev.target.result;
    omrPreview.classList.remove('hidden');
    dropInner.classList.add('hidden');
  };
  reader.readAsDataURL(file);
}

/* ─────────────────────────────────────────────────────────────
   ANALYZE OMR SHEET
───────────────────────────────────────────────────────────── */
async function analyzeOMR() {
  const file = omrInput.files[0];
  if (!file) { toast('Please select an OMR sheet image first.', 'error'); return; }

  const mode    = document.querySelector('input[name="keyMode"]:checked').value;
  const examId  = document.getElementById('examIdInput').value.trim();

  // Build FormData (multipart)
  const fd = new FormData();
  fd.append('image', file);
  fd.append('exam_id', examId);

  if (mode === 'manual') {
    const keyText = document.getElementById('answerKeyTextarea').value.trim();
    if (!keyText) { toast('Please enter the answer key JSON.', 'error'); return; }
    try { JSON.parse(keyText); } catch {
      toast('Invalid answer key JSON. Please check the format.', 'error'); return;
    }
    fd.append('answer_key', keyText);
  }

  // Show loading, hide previous results
  document.getElementById('loadingCard').classList.remove('hidden');
  document.getElementById('resultsSection').classList.add('hidden');
  document.getElementById('analyzeBtn').disabled = true;

  try {
    const res = await fetch(`${API}/analyze`, { method: 'POST', body: fd });
    const json = await res.json();

    if (!res.ok || !json.success) {
      throw new Error(json.error || 'Analysis failed.');
    }

    currentResult = json.data;
    renderResults(json.data);
    toast('OMR sheet analyzed successfully!', 'success');

  } catch (err) {
    console.error(err);
    toast('Error: ' + err.message, 'error');
  } finally {
    document.getElementById('loadingCard').classList.add('hidden');
    document.getElementById('analyzeBtn').disabled = false;
  }
}

/* ─────────────────────────────────────────────────────────────
   RENDER RESULTS
───────────────────────────────────────────────────────────── */
function renderResults(data) {
  const sec = document.getElementById('resultsSection');

  // Stat cards
  document.getElementById('resRegisterNo').textContent = data.register_no || 'UNKNOWN';
  document.getElementById('resScore').textContent      = formatScore(data.score);
  document.getElementById('resCorrect').textContent    = data.total_correct    ?? '—';
  document.getElementById('resWrong').textContent      = data.total_wrong      ?? '—';
  document.getElementById('resUnattempted').textContent = data.unattempted     ?? '—';

  // Per-question table
  const tbody = document.getElementById('resultsTableBody');
  tbody.innerHTML = '';
  const detailed = data.detailed_results || {};
  const questions = Object.keys(detailed).sort((a, b) => parseInt(a) - parseInt(b));

  if (questions.length === 0) {
    tbody.innerHTML = '<tr><td colspan="5" style="text-align:center;color:var(--muted)">No detailed results available.</td></tr>';
  } else {
    questions.forEach(q => {
      const d = detailed[q];
      const mark  = d.mark ?? 0;
      const stAns = d.student_answer || '—';
      const crAns = d.correct_answer || '—';

      const statusClass = mark === 1 ? 'badge-correct' : mark === -1 ? 'badge-wrong' : 'badge-unattempted';
      const statusText  = mark === 1 ? '✔ Correct'    : mark === -1 ? '✘ Wrong'    : '○ Unattempted';
      const markClass   = mark === 1 ? 'mark-correct' : mark === -1 ? 'mark-wrong' : 'mark-unatt';
      const markText    = mark === 1 ? '+1' : mark === -1 ? '−1' : '0';

      const tr = document.createElement('tr');
      tr.innerHTML = `
        <td><strong>${q}</strong></td>
        <td style="font-weight:600">${stAns}</td>
        <td>${crAns}</td>
        <td class="${markClass}">${markText}</td>
        <td><span class="badge ${statusClass}">${statusText}</span></td>
      `;
      tbody.appendChild(tr);
    });
  }

  sec.classList.remove('hidden');
  sec.scrollIntoView({ behavior: 'smooth', block: 'start' });
}

function formatScore(score) {
  if (score === undefined || score === null) return '—';
  const prefix = score > 0 ? '+' : '';
  return `${prefix}${score}`;
}

/* ─────────────────────────────────────────────────────────────
   RESET / EXPORT
───────────────────────────────────────────────────────────── */
function resetScan() {
  omrInput.value = '';
  omrPreview.src = '';
  omrPreview.classList.add('hidden');
  dropInner.classList.remove('hidden');
  document.getElementById('resultsSection').classList.add('hidden');
  document.getElementById('examIdInput').value = '';
  currentResult = null;
  window.scrollTo({ top: 0, behavior: 'smooth' });
}

function exportResults() {
  if (!currentResult) { toast('No results to export.', 'error'); return; }
  const blob = new Blob([JSON.stringify(currentResult, null, 2)], { type: 'application/json' });
  const url  = URL.createObjectURL(blob);
  const a    = document.createElement('a');
  a.href     = url;
  a.download = `omr_result_${currentResult.register_no || 'unknown'}.json`;
  a.click();
  URL.revokeObjectURL(url);
  toast('Results exported.', 'info');
}

/* ─────────────────────────────────────────────────────────────
   ANSWER KEY HELPERS
───────────────────────────────────────────────────────────── */
function formatAnswerKey() {
  const ta = document.getElementById('answerKeyTextarea');
  try {
    ta.value = JSON.stringify(JSON.parse(ta.value), null, 2);
    toast('JSON formatted.', 'info');
  } catch { toast('Invalid JSON — cannot format.', 'error'); }
}

function generateSampleKey() {
  const sample = {};
  for (let i = 1; i <= 10; i++) {
    sample[i] = ['A','B','C','D'][Math.floor(Math.random() * 4)];
  }
  document.getElementById('answerKeyTextarea').value = JSON.stringify(sample, null, 2);
  toast('Sample answer key (10 questions) inserted.', 'info');
}

/* ─────────────────────────────────────────────────────────────
   SAVE ANSWER KEY
───────────────────────────────────────────────────────────── */
async function saveAnswerKey() {
  const examId  = document.getElementById('akExamId').value.trim();
  const subject = document.getElementById('akSubject').value.trim();
  const keyText = document.getElementById('akAnswers').value.trim();

  if (!examId) { toast('Exam ID is required.', 'error'); return; }
  if (!keyText) { toast('Answers JSON is required.', 'error'); return; }

  let answers;
  try { answers = JSON.parse(keyText); } catch {
    toast('Invalid JSON. Please check the format.', 'error'); return;
  }

  const msgEl = document.getElementById('akMessage');

  try {
    const res = await fetch(`${API}/answer-key`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ exam_id: examId, subject, answers })
    });
    const json = await res.json();

    if (!res.ok || !json.success) throw new Error(json.error || 'Failed to save.');

    setMessage(msgEl, 'success', `✔ Answer key saved for exam: ${examId}`);
    toast('Answer key saved!', 'success');
    loadExamList();
  } catch (err) {
    setMessage(msgEl, 'error', '✘ ' + err.message);
    toast('Error: ' + err.message, 'error');
  }
}

/* ─────────────────────────────────────────────────────────────
   LOAD EXAM LIST
───────────────────────────────────────────────────────────── */
async function loadExamList() {
  const container = document.getElementById('examListContainer');
  container.innerHTML = '<div class="empty-state">Loading…</div>';

  try {
    const res  = await fetch(`${API}/answer-key`);
    const json = await res.json();
    if (!json.success) throw new Error(json.error || 'Failed to load.');

    const exams = json.exams || [];
    if (exams.length === 0) {
      container.innerHTML = '<div class="empty-state">No answer keys saved yet.</div>';
      return;
    }

    container.innerHTML = '';
    exams.forEach(exam => {
      const div = document.createElement('div');
      div.className = 'exam-item';
      div.innerHTML = `
        <div>
          <div class="exam-item-id">${escHtml(exam.exam_id)}</div>
          <div class="exam-item-sub">${escHtml(exam.subject || 'No subject')}</div>
        </div>
        <div class="exam-item-meta">
          ${exam.total_questions} questions<br>
          <small>${fmtDate(exam.created_at)}</small>
        </div>
      `;
      div.onclick = () => {
        document.getElementById('akExamId').value = exam.exam_id;
        loadAnswerKeyDetail(exam.exam_id);
      };
      container.appendChild(div);
    });
  } catch (err) {
    container.innerHTML = `<div class="empty-state" style="color:var(--red)">Error: ${err.message}</div>`;
  }
}

async function loadAnswerKeyDetail(examId) {
  try {
    const res  = await fetch(`${API}/answer-key?exam_id=${encodeURIComponent(examId)}`);
    const json = await res.json();
    if (json.success && json.answers) {
      document.getElementById('akAnswers').value = JSON.stringify(json.answers, null, 2);
    }
  } catch { /* silent */ }
}

/* ─────────────────────────────────────────────────────────────
   LOAD RESULTS HISTORY
───────────────────────────────────────────────────────────── */
async function loadResults() {
  const regNo  = document.getElementById('filterRegNo').value.trim();
  const examId = document.getElementById('filterExamId').value.trim();
  const container = document.getElementById('historyContainer');

  container.innerHTML = '<div class="empty-state">Loading…</div>';

  try {
    let url = `${API}/results`;
    const params = [];
    if (regNo)  params.push(`register_no=${encodeURIComponent(regNo)}`);
    if (examId) params.push(`exam_id=${encodeURIComponent(examId)}`);
    if (params.length) url += '?' + params.join('&');

    const res  = await fetch(url);
    const json = await res.json();

    if (!json.success) throw new Error(json.error || 'Failed to load results.');

    const results = json.results || [];
    if (results.length === 0) {
      container.innerHTML = '<div class="empty-state">No results found.</div>';
      return;
    }

    const table = document.createElement('table');
    table.className = 'history-table';
    table.innerHTML = `
      <thead><tr>
        <th>#</th>
        <th>Register No.</th>
        <th>Exam ID</th>
        <th>Score</th>
        <th>Correct</th>
        <th>Wrong</th>
        <th>Unattempted</th>
        <th>Scanned At</th>
      </tr></thead>
      <tbody></tbody>
    `;

    const tbody = table.querySelector('tbody');
    results.forEach((r, i) => {
      const d   = r.detail || {};
      const tr  = document.createElement('tr');
      const sc  = r.score;
      const scC = sc > 0 ? 'status-correct' : sc < 0 ? 'status-wrong' : '';
      tr.innerHTML = `
        <td>${i + 1}</td>
        <td><strong>${escHtml(r.register_no)}</strong></td>
        <td>${escHtml(r.exam_id || '—')}</td>
        <td class="${scC}"><strong>${r.score >= 0 ? '+' : ''}${r.score}</strong></td>
        <td style="color:var(--green)">${d.total_correct    ?? '—'}</td>
        <td style="color:var(--red)"  >${d.total_wrong      ?? '—'}</td>
        <td style="color:var(--gray)" >${d.unattempted      ?? '—'}</td>
        <td style="color:var(--muted);font-size:.78rem">${fmtDate(r.scanned_at)}</td>
      `;
      tbody.appendChild(tr);
    });

    container.innerHTML = '';
    container.appendChild(table);
    toast(`Loaded ${results.length} result(s).`, 'info');

  } catch (err) {
    container.innerHTML = `<div class="empty-state" style="color:var(--red)">Error: ${err.message}</div>`;
  }
}

/* ─────────────────────────────────────────────────────────────
   TOAST NOTIFICATIONS
───────────────────────────────────────────────────────────── */
function toast(msg, type = 'info') {
  const tc   = document.getElementById('toastContainer');
  const div  = document.createElement('div');
  div.className = `toast ${type}`;
  div.textContent = msg;
  tc.appendChild(div);
  setTimeout(() => { div.style.opacity = '0'; setTimeout(() => div.remove(), 300); }, 3500);
}

/* ─────────────────────────────────────────────────────────────
   UTILITIES
───────────────────────────────────────────────────────────── */
function setMessage(el, type, text) {
  el.className = `message-box ${type}`;
  el.textContent = text;
  el.classList.remove('hidden');
}

function escHtml(s) {
  if (!s) return '';
  return String(s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;');
}

function fmtDate(s) {
  if (!s) return '—';
  try { return new Date(s).toLocaleString(); } catch { return s; }
}

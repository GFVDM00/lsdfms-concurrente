'use strict';
const $ = id => document.getElementById(id);
const number = (value, digits = 0) => new Intl.NumberFormat('es-PE', { maximumFractionDigits: digits }).format(value);
const bytes = value => value >= 1073741824 ? `${number(value / 1073741824, 2)} GB` : `${number(value / 1048576, 2)} MB`;
let token = sessionStorage.getItem('lsdfms-token') || '';
let requests = [], benchmarks = [], refreshing = false;
const pending = new Set();
$('token').value = token;

function notice(message, error = false) {
  $('notice').textContent = message;
  $('notice').classList.toggle('error', error);
}
async function api(path, options = {}) {
  const headers = { ...options.headers };
  if (token) headers.Authorization = `Bearer ${token}`;
  if (options.body) headers['Content-Type'] = 'application/json';
  const response = await fetch(path, { ...options, headers });
  const body = await response.json();
  if (!response.ok) throw new Error(body.message || body.error || `HTTP ${response.status}`);
  return { body, status: response.status };
}
async function perform(path, method, body) {
  const result = await api(path, { method, body: body === undefined ? undefined : JSON.stringify(body) });
  if (result.status === 202) {
    pending.add(result.body.requestId);
    notice(`Solicitud aceptada: ${result.body.requestId}. Consulta su avance en el historial; no hace falta enviarla otra vez.`);
  } else {
    notice(result.body.message || 'Operación completada.');
    if (result.body.offset >= 0) $('policy-form').elements.offset.value = result.body.offset;
  }
  await refresh();
}
async function action(button, task) {
  button.disabled = true;
  try { await task(); } catch (error) { notice(error.message, true); }
  finally { button.disabled = false; }
}
$('access-form').addEventListener('submit', event => {
  event.preventDefault(); token = $('token').value.trim();
  sessionStorage.setItem('lsdfms-token', token);
  notice('Conectando…'); refresh();
});
document.querySelectorAll('[data-maintenance]').forEach(button => button.addEventListener('click', () =>
  action(button, () => perform(`/api/maintenance?operation=${button.dataset.maintenance}`, 'POST'))));
function policy() {
  const data = Object.fromEntries(new FormData($('policy-form')));
  delete data.offset;
  data.id = Number(data.id); data.prima = Number(data.prima);
  if (!Number.isSafeInteger(data.id)) throw new Error('ID fuera del rango entero admitido por el navegador.');
  return data;
}
function offset() {
  const value = $('policy-form').elements.offset.value;
  if (!/^\d+$/.test(value)) throw new Error('Primero busca la póliza o introduce su offset.');
  return value;
}
$('policy-form').addEventListener('submit', event => {
  event.preventDefault(); action(event.submitter, () => perform('/api/policies', 'POST', policy()));
});
$('update').addEventListener('click', () => {
  if ($('policy-form').reportValidity()) action($('update'), () => perform(`/api/policies?offset=${offset()}`, 'PUT', policy()));
});
$('delete').addEventListener('click', () => action($('delete'), () => perform(`/api/policies?offset=${offset()}`, 'DELETE')));
$('search-form').addEventListener('submit', event => {
  event.preventDefault();
  action(event.submitter, async () => {
    const query = new URLSearchParams(new FormData(event.target));
    const { body } = await api(`/api/search?${query}`);
    $('search-result').textContent = JSON.stringify(body, null, 2);
    for (const [key, value] of Object.entries(body)) {
      const field = $('policy-form').elements.namedItem(key);
      if (field) field.value = value;
    }
    notice('Póliza cargada en el formulario.');
  });
});
function cell(row, text, className) {
  const td = row.insertCell(); td.textContent = text;
  if (className) td.className = className;
  return td;
}
function renderRequests() {
  const body = $('requests'); body.replaceChildren();
  if (!requests.length) { const row = body.insertRow(); cell(row, 'Sin solicitudes.').colSpan = 6; }
  for (const request of requests.slice(-100).reverse()) {
    const row = body.insertRow();
    const id = cell(row, request.requestId.slice(0, 8)); id.title = request.requestId;
    cell(row, request.type); cell(row, request.state, `state-${request.state}`);
    cell(row, `${number(request.queueWaitMs, 1)} ms`); cell(row, `${number(request.processingMs, 1)} ms`);
    const actionCell = row.insertCell();
    if (request.state === 'QUEUED') {
      const button = document.createElement('button'); button.textContent = 'Cancelar'; button.className = 'secondary';
      button.addEventListener('click', () => action(button, () => perform(`/api/requests?id=${encodeURIComponent(request.requestId)}`, 'DELETE')));
      actionCell.append(button);
    } else { actionCell.textContent = request.error || request.result?.message || '—'; }
    if (pending.has(request.requestId) && ['COMPLETED', 'FAILED', 'CANCELLED'].includes(request.state)) {
      pending.delete(request.requestId);
      notice(request.result?.message || request.error || `Solicitud ${request.state}`, request.state !== 'COMPLETED');
      if (request.result?.offset >= 0) $('policy-form').elements.offset.value = request.result.offset;
    }
  }
}
async function refresh() {
  if (refreshing) return;
  refreshing = true;
  try {
    const [status, metrics, history] = await Promise.all([
      api('/api/status'), api('/api/metrics'), api('/api/requests')
    ]);
    const s = status.body, m = metrics.body;
    $('connection').textContent = 'Conectado';
    $('active').textContent = number(s.activeRecords);
    $('records-detail').textContent = `${number(s.totalRecords)} totales · ${number(s.deletedRecords)} eliminados`;
    $('data-size').textContent = bytes(m.dataBytes); $('disk-free').textContent = `${bytes(m.diskFreeBytes)} libres en disco`;
    $('queue-size').textContent = `${m.queueSize} / ${m.queueCapacity}`;
    $('requests-detail').textContent = `${m.completed} completadas · ${m.failed} fallidas · ${m.rejected} rechazadas`;
    $('index-state').textContent = s.snapshotOnly ? 'Mantenimiento' : s.isIndexSynced ? 'Sincronizados' : 'Desactualizados';
    $('snapshot-state').textContent = s.snapshotOnly ? 'Contadores de la última lectura confirmada' : `Actualizado ${new Date().toLocaleTimeString('es-PE')}`;
    $('cpu').value = Math.max(0, m.processCpuLoad);
    $('cpu-text').textContent = m.processCpuLoad < 0 ? 'No disponible' : `${number(m.processCpuLoad * 100, 1)} % · ${m.processors} procesadores disponibles`;
    $('heap').value = m.heapUsedBytes / m.heapMaxBytes;
    $('heap-text').textContent = `${bytes(m.heapUsedBytes)} / ${bytes(m.heapMaxBytes)}`;
    $('configuration').textContent = `PACK: ${m.packThreads} hilos · INDEX: ${m.indexThreads || 'uno por columna'} · Presupuesto de entradas INDEX: ${m.indexMemoryMb} MB`;
    requests = history.body; renderRequests();
    if ($('notice').textContent === 'Cargando métricas del servidor…') notice('Servidor listo. Puedes insertar una póliza o cargar tus resultados de benchmarking.');
  } catch (error) {
    $('connection').textContent = 'Sin conexión / acceso'; notice(error.message, true);
  } finally { refreshing = false; }
}
$('export-requests').addEventListener('click', () => {
  const url = URL.createObjectURL(new Blob([JSON.stringify(requests, null, 2)], { type: 'application/json' }));
  const link = document.createElement('a'); link.href = url; link.download = 'lsdfms-solicitudes.json'; link.click();
  URL.revokeObjectURL(url);
});
$('benchmark-file').addEventListener('change', async event => {
  try {
    const file = event.target.files[0]; if (!file) return;
    if (file.size > 1048576) throw new Error('El resumen CSV debe ser menor de 1 MB.');
    const lines = (await file.text()).trim().split(/\r?\n/);
    const headers = lines.shift().split(',');
    const required = ['operacion', 'registros', 'hilos', 'tiempo_ms', 'speedup', 'eficiencia'];
    if (!required.every(key => headers.includes(key))) throw new Error('Carga el CSV de resumen de BenchmarkRunner, no el de muestras.');
    const parsed = lines.filter(Boolean).map(line => Object.fromEntries(line.split(',').map((value, i) => [headers[i], value])));
    if (!parsed.length || parsed.some(row => !['PACK', 'INDEX'].includes(row.operacion)
      || required.slice(1).some(key => !Number.isFinite(Number(row[key])) || Number(row[key]) < 0))) throw new Error('CSV sin mediciones válidas.');
    benchmarks = parsed;
    $('benchmark-source').textContent = `${file.name} · ${benchmarks.length} configuraciones. Las eficiencias son respecto de los hilos solicitados. Costo estimado únicamente de cómputo.`;
    renderBenchmarks(); notice('Resultados cargados desde tu archivo.');
  } catch (error) { notice(error.message, true); }
});
$('hourly-rate').addEventListener('input', renderBenchmarks);
function renderBenchmarks() {
  const body = $('benchmarks'), chart = $('chart'); body.replaceChildren(); chart.replaceChildren();
  const hourly = $('hourly-rate').value === '' ? null : Number($('hourly-rate').value);
  const maximum = Math.max(1, ...benchmarks.map(row => Number(row.speedup)));
  for (const sample of benchmarks) {
    const row = body.insertRow();
    const cost = hourly !== null && hourly >= 0 && Number(sample.registros) > 0
      ? hourly * Number(sample.tiempo_ms) / 3600000 / (Number(sample.registros) / 1000000) : null;
    [sample.operacion, sample.hilos, sample.muestras || '—', number(sample.tiempo_ms, 2),
      sample.desviacion_ms ? number(sample.desviacion_ms, 2) : '—', `${number(sample.speedup, 3)}×`,
      `${number(Number(sample.eficiencia) * 100, 1)} %`, sample.registros_segundo ? number(sample.registros_segundo) : '—',
      cost === null ? '—' : cost.toFixed(6)].forEach(value => cell(row, value));
    const item = document.createElement('div'); item.className = 'chart-row';
    const label = document.createElement('span'); label.textContent = `${sample.operacion} · ${sample.hilos} hilos`;
    const track = document.createElement('div'); track.className = 'chart-track';
    const bar = document.createElement('div'); bar.className = 'chart-bar'; bar.style.width = `${Number(sample.speedup) / maximum * 100}%`; track.append(bar);
    const value = document.createElement('span'); value.textContent = `${number(sample.speedup, 2)}×`;
    item.append(label, track, value); chart.append(item);
  }
}
refresh(); setInterval(refresh, 2000);

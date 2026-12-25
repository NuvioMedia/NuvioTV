package com.nuvio.tv.core.server

import android.content.Context
import android.content.res.Configuration
import com.nuvio.tv.R
import com.nuvio.tv.core.usenet.DEFAULT_API_PATH
import com.nuvio.tv.core.usenet.DEFAULT_USENET_ADDON_NAME_FORMAT
import com.nuvio.tv.core.usenet.LEGACY_USENET_INDEXER_NAME_TOKEN
import com.nuvio.tv.core.usenet.UsenetIndexer
import com.nuvio.tv.core.usenet.UsenetIndexerVariable
import com.nuvio.tv.core.usenet.UsenetSourceConfiguration
import com.nuvio.tv.core.usenet.formatUsenetAddonName
import com.nuvio.tv.core.usenet.usenetIndexerPreviewMetadata
import java.util.Locale

object UsenetSourcesWebPage {
    /** The app's chosen language, which may differ from the system one. */
    fun localized(base: Context): Context {
        val tag = base.getSharedPreferences("app_locale", Context.MODE_PRIVATE).getString("locale_tag", null)
        if (tag.isNullOrEmpty()) return base
        val config = Configuration(base.resources.configuration)
        config.setLocale(Locale.forLanguageTag(tag))
        return base.createConfigurationContext(config)
    }

    fun html(context: Context): String {
        fun s(id: Int) = context.getString(id).html()
        fun js(id: Int) = context.getString(id).js()
        val priorities = (1..5).joinToString("") { p ->
            val label = when (p) {
                1 -> context.getString(R.string.usenet_priority_highest, p)
                5 -> context.getString(R.string.usenet_priority_lowest, p)
                else -> p.toString()
            }
            """<option value="$p">${label.html()}</option>"""
        }
        val fetchLimits = (listOf(-1, 0) + UsenetSourceConfiguration.INDEXER_RESULT_CHOICES).joinToString("") { limit ->
            val label = when (limit) {
                -1 -> s(R.string.usenet_fetch_default)
                0 -> s(R.string.usenet_fetch_unlimited)
                else -> limit.toString()
            }
            """<option value="$limit">$label</option>"""
        }
        val exampleCustomName = context.getString(R.string.usenet_indexer_example_custom_name)
        val exampleMetadata = usenetIndexerPreviewMetadata(context.getString(R.string.usenet_indexer_example_tagline))
        val formatVariables = UsenetIndexerVariable.entries.joinToString("") { variable ->
            val example = formatUsenetAddonName(variable.token, exampleCustomName, exampleMetadata).html()
            """<option value="${variable.token}" data-example="$example">${variable.token} · ${s(variable.descriptionRes)}</option>"""
        }
        val timeouts = (listOf(-1) + UsenetIndexer.TIMEOUT_CHOICES).joinToString("") { seconds ->
            val label = if (seconds == -1) context.getString(R.string.usenet_indexer_timeout_default, UsenetIndexer.DEFAULT_TIMEOUT_SECONDS)
                else context.getString(R.string.usenet_seconds, seconds)
            """<option value="$seconds">${label.html()}</option>"""
        }
        return """
<!DOCTYPE html>
<html ${WebPageDirection.htmlAttributes(context)}>
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<meta name="referrer" content="no-referrer">
<title>${context.getString(R.string.app_name).html()} - ${s(R.string.usenet_sources_title)}</title>
<style>
  * { margin: 0; padding: 0; box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
  body { font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif; background: #000; color: #fff; line-height: 1.5; }
  .page { max-width: 600px; margin: 0 auto; padding: 0 1.25rem 5rem; }
  .header { text-align: center; padding: 2.5rem 0 2rem; border-bottom: 1px solid rgba(255,255,255,0.05); margin-bottom: 2rem; }
  .header img { height: 36px; margin-bottom: 0.5rem; filter: brightness(0) invert(1); opacity: 0.9; }
  .header p { font-size: 0.875rem; font-weight: 300; color: rgba(255,255,255,0.4); }
  .intro { color: rgba(255,255,255,0.5); font-size: 0.875rem; font-weight: 300; margin-bottom: 2rem; }
  .tabs { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 0.5rem; margin-bottom: 1.5rem; }
  .tab { border: 1px solid rgba(255,255,255,0.12); border-radius: 999px; background: transparent; color: rgba(255,255,255,0.58);
    font: inherit; font-size: 0.875rem; font-weight: 600; padding: 0.8rem 0.4rem; }
  .tabs .backup-tab { grid-column: 1 / -1; }
  .backup-section { background: #101113; border: 1px solid #292c30; border-radius: 16px; padding: 1rem; margin-bottom: 0.75rem; }
  .backup-section h2 { font-size: 1rem; margin-bottom: 0.5rem; }
  .backup-section .check { align-items: flex-start; margin: 0.65rem 0 0; padding: 0.65rem; border: 1px solid #35383d; border-radius: 12px; }
  .backup-section .check:focus-within { border-color: #fff; }
  .backup-section .check input { flex: 0 0 auto; margin: 0.25rem 0 0; }
  .backup-section .check span { letter-spacing: normal; }
  .backup-section .check small { display: block; color: #b6b9bf; font-size: 0.79rem; }
  .backup-section .add { margin-top: 0.75rem; }
  .backup-copy { color: #b6b9bf; font-size: 0.85rem; margin-bottom: 0.5rem; }
  .backup-section input[type=file] { margin: 0.25rem 0 0; padding: 0.6rem; font-size: 0.85rem; }
  #backupStatus:empty { display: none; }
  .tab.active { background: #fff; border-color: #fff; color: #000; }
  .item { display: block; width: 100%; text-align: start; background: rgba(255,255,255,0.04); border: 1px solid rgba(255,255,255,0.08);
    border-radius: 16px; padding: 0.9rem 1rem; margin-bottom: 0.6rem; color: #fff; font: inherit; }
  .item b { display: block; font-weight: 600; }
  .item span { color: rgba(255,255,255,0.45); font-size: 0.8rem; word-break: break-all; }
  .empty { color: rgba(255,255,255,0.35); font-size: 0.875rem; margin-bottom: 1rem; }
  form { display: none; margin-top: 1rem; }
  form.open { display: block; }
  fieldset { border: 0; min-width: 0; }
  .form-title { font-weight: 700; margin-bottom: 1rem; }
  .hint { color: rgba(255,255,255,0.42); font-size: 0.8rem; font-weight: 300; margin: -0.5rem 0 1rem; }
  label { display: block; font-size: 0.72rem; font-weight: 500; color: rgba(255,255,255,0.4); letter-spacing: 0.08em;
    text-transform: uppercase; margin: 0 0 0.4rem; }
  input, select { width: 100%; background: transparent; border: 1px solid rgba(255,255,255,0.15); border-radius: 12px;
    padding: 0.75rem 0.85rem; color: #fff; font: inherit; font-size: 1rem; margin-bottom: 1rem; }
  input:focus, select:focus { outline: none; border-color: rgba(255,255,255,0.5); }
  select option { color: #000; }
  .row { display: grid; grid-template-columns: 1fr 1fr; gap: 0.75rem; }
  .check { display: flex; align-items: center; gap: 0.6rem; margin-bottom: 1rem; text-transform: none; letter-spacing: 0;
    font-size: 0.9rem; color: rgba(255,255,255,0.75); }
  #iAdvanced summary { cursor: pointer; padding: 0.6rem 0; }
  .check input { width: auto; margin: 0; accent-color: #fff; }
  .actions { display: flex; gap: 0.6rem; margin-top: 0.5rem; }
  .btn { flex: 1; background: transparent; border: 1px solid rgba(255,255,255,0.25); border-radius: 100px; padding: 0.8rem 1rem;
    color: #fff; font: inherit; font-size: 0.875rem; font-weight: 500; }
  .btn.primary { background: #fff; color: #000; border-color: #fff; }
  .btn:disabled { opacity: 0.4; }
  .preview { display: block; padding: 0.75rem 0.85rem; border-radius: 12px; background: rgba(255,255,255,0.07);
    color: rgba(255,255,255,0.75); font-size: 0.875rem; overflow-wrap: anywhere; margin-bottom: 1rem; }
  .add { width: 100%; margin-top: 0.4rem; }
  .status { min-height: 1.5rem; margin-top: 1rem; font-size: 0.875rem; text-align: center; color: rgba(135,239,172,0.95); }
  .status.error { color: rgba(207,102,121,0.95); }
${UsenetRankingWebPage.style}
</style>
</head>
<body>
<div class="page">
  <div class="header">
    <img src="/logo.png" alt="" onerror="this.remove()">
    <p>${s(R.string.usenet_sources_title)}</p>
  </div>
  <div class="intro">${s(R.string.usenet_phone_intro)}</div>
  <div class="tabs">
    <button class="tab active" type="button" data-tab="providers">${s(R.string.usenet_phone_providers)}</button>
    <button class="tab" type="button" data-tab="indexers">${s(R.string.usenet_phone_indexers)}</button>
    <button class="tab" type="button" data-tab="ranking">${s(R.string.usenet_ranking_tab)}</button>
    <button class="tab" type="button" data-tab="formatter">${s(R.string.usenet_phone_formatter)}</button>
    <button class="tab backup-tab" type="button" data-tab="backup">${s(R.string.usenet_backup_title)}</button>
  </div>

  <div id="panel-providers">
    <div id="providerList"></div>
    <button class="btn add" type="button" id="addProvider">${s(R.string.usenet_add_provider)}</button>
    <form id="providerForm" autocomplete="off">
      <div class="form-title" id="providerTitle"></div>
      <label for="pName">${s(R.string.usenet_source_name)}</label>
      <input id="pName" required>
      <label for="pHost">${s(R.string.usenet_provider_host)}</label>
      <input id="pHost" autocapitalize="none" spellcheck="false" inputmode="url" required>
      <div class="row">
        <div><label for="pPort">${s(R.string.usenet_provider_port)}</label><input id="pPort" type="number" inputmode="numeric" min="1" max="65535"></div>
        <div><label for="pConnections">${s(R.string.usenet_provider_connections)}</label><input id="pConnections" type="number" inputmode="numeric" min="1" max="4096"></div>
      </div>
      <label class="check"><input type="checkbox" id="pTls"> ${s(R.string.usenet_provider_tls)}</label>
      <label for="pUser">${s(R.string.usenet_provider_username)}</label>
      <input id="pUser" autocapitalize="none" spellcheck="false">
      <label for="pPassword">${s(R.string.usenet_provider_password)}</label>
      <input id="pPassword" type="password" autocomplete="new-password">
      <label for="pPriority">${s(R.string.usenet_priority)}</label>
      <select id="pPriority">$priorities</select>
      <div class="hint">${s(R.string.usenet_provider_priority_hint)}</div>
      <div class="actions">
        <button class="btn" type="button" data-cancel>${s(R.string.action_cancel)}</button>
        <button class="btn" type="button" id="testProvider">${s(R.string.usenet_provider_test)}</button>
        <button class="btn primary" type="submit">${s(R.string.action_save)}</button>
      </div>
    </form>
  </div>

  <div id="panel-indexers" hidden>
    <div id="indexerList"></div>
    <button class="btn add" type="button" id="addIndexer">${s(R.string.usenet_add_indexer)}</button>
    <form id="indexerForm" autocomplete="off">
      <div class="form-title" id="indexerTitle"></div>
      <div class="hint" style="margin-top:0">${s(R.string.usenet_indexer_hint)}</div>
      <label for="iName">${s(R.string.usenet_source_name)}</label>
      <input id="iName" required>
      <label for="iUrl">${s(R.string.usenet_indexer_url)}</label>
      <input id="iUrl" type="url" autocapitalize="none" spellcheck="false" placeholder="https://indexer.example" required>
      <label for="iPath">${s(R.string.usenet_indexer_api_path)}</label>
      <input id="iPath" autocapitalize="none" spellcheck="false" placeholder="/api">
      <label for="iKey">${s(R.string.usenet_indexer_key)}</label>
      <input id="iKey" type="password" autocomplete="new-password" autocapitalize="none" spellcheck="false">
      <label for="iFetchLimit">${s(R.string.usenet_fetch_limit)}</label>
      <select id="iFetchLimit">$fetchLimits</select>
      <div class="hint">${s(R.string.usenet_fetch_limit_description)}</div>
      <label for="iPriority">${s(R.string.usenet_priority)}</label>
      <select id="iPriority">$priorities</select>
      <div class="hint">${s(R.string.usenet_indexer_priority_hint)}</div>
      <label for="iSearchMode">${s(R.string.usenet_search_mode)}</label>
      <select id="iSearchMode">
        <option value="AUTO">${s(R.string.usenet_search_auto)}</option>
        <option value="FORCED_QUERY">${s(R.string.usenet_search_forced_query)}</option>
        <option value="BOTH">${s(R.string.usenet_search_both)}</option>
      </select>
      <div class="hint">${s(R.string.usenet_search_mode_hint)}</div>
      <details id="iAdvanced">
        <summary>${s(R.string.settings_advanced)}</summary>
        <label class="check"><input type="checkbox" id="iRejectConflicts" aria-describedby="iRejectHint"> ${s(R.string.usenet_reject_conflicting_ids)}</label>
        <div class="hint" id="iRejectHint">${s(R.string.usenet_reject_conflicting_ids_hint)}</div>
        <label class="check"><input type="checkbox" id="iStrictTitle" aria-describedby="iStrictHint"> ${s(R.string.usenet_strict_title_matching)}</label>
        <div class="hint" id="iStrictHint">${s(R.string.usenet_strict_title_matching_hint)}</div>
        <label for="iMovieCats">${s(R.string.usenet_indexer_movie_categories)}</label>
        <input id="iMovieCats" autocapitalize="none" spellcheck="false" placeholder="${UsenetIndexer.DEFAULT_MOVIE_CATEGORIES}">
        <label for="iTvCats">${s(R.string.usenet_indexer_tv_categories)}</label>
        <input id="iTvCats" autocapitalize="none" spellcheck="false" placeholder="${UsenetIndexer.DEFAULT_TV_CATEGORIES}">
        <div class="hint">${context.getString(R.string.usenet_indexer_categories_hint, UsenetIndexer.DEFAULT_MOVIE_CATEGORIES,
            UsenetIndexer.DEFAULT_TV_CATEGORIES).html()}</div>
        <label for="iTimeout">${s(R.string.usenet_indexer_timeout)}</label>
        <select id="iTimeout">$timeouts</select>
        <div class="hint">${s(R.string.usenet_indexer_timeout_description)}</div>
        <label for="iSearchUa">${s(R.string.usenet_search_user_agent)}</label>
        <input id="iSearchUa" autocapitalize="none" spellcheck="false" maxlength="256"
          placeholder="${s(R.string.usenet_user_agent_use_global)}">
        <div class="hint">${s(R.string.usenet_indexer_search_user_agent_description)}</div>
        <label for="iDownloadUa">${s(R.string.usenet_download_user_agent)}</label>
        <input id="iDownloadUa" autocapitalize="none" spellcheck="false" maxlength="256"
          placeholder="${s(R.string.usenet_user_agent_use_global)}">
        <div class="hint">${s(R.string.usenet_indexer_download_user_agent_description)}</div>
      </details>
      <div class="actions">
        <button class="btn" type="button" data-cancel>${s(R.string.action_cancel)}</button>
        <button class="btn" type="button" id="testIndexer">${s(R.string.usenet_test_indexer)}</button>
        <button class="btn primary" type="submit">${s(R.string.action_save)}</button>
      </div>
    </form>
  </div>

${UsenetRankingWebPage.panel(context)}
  <div id="panel-formatter" hidden>
    <form id="formatterForm" class="open" autocomplete="off">
      <fieldset id="formatterFields" disabled>
        <label for="customAddonName">${s(R.string.usenet_custom_addon_name)}</label>
        <input id="customAddonName" aria-describedby="customAddonNameHint">
        <div class="hint" id="customAddonNameHint">${s(R.string.usenet_custom_addon_name_hint)}</div>
        <label for="addonNameFormat">${s(R.string.usenet_addon_name_template)}</label>
        <input id="addonNameFormat" placeholder="$DEFAULT_USENET_ADDON_NAME_FORMAT" autocapitalize="off" spellcheck="false" aria-describedby="formatHint">
        <div class="hint" id="formatHint">${s(R.string.usenet_addon_name_format_hint)}</div>
        <label for="formatVariable">${s(R.string.usenet_addon_name_insert_variable)}</label>
        <select id="formatVariable">
          <option value="">${s(R.string.usenet_phone_choose_variable)}</option>
          $formatVariables
        </select>
        <output id="formatPreview" class="preview" for="addonNameFormat" aria-live="polite"></output>
        <div class="actions">
          <button class="btn primary" id="saveFormatter" type="submit">${s(R.string.action_save)}</button>
        </div>
      </fieldset>
    </form>
  </div>

  <div id="panel-backup" hidden>
    <div class="backup-section" aria-labelledby="backupExportTitle">
      <h2 id="backupExportTitle">${s(R.string.usenet_backup_export_title)}</h2>
      <fieldset id="backupScope" aria-labelledby="backupExportTitle">
        <label class="check">
          <input type="radio" name="backupScope" value="settings" checked>
          <span><b>${s(R.string.usenet_backup_settings_only)}</b><small>${s(R.string.usenet_backup_settings_only_description)}</small></span>
        </label>
        <label class="check">
          <input type="radio" name="backupScope" value="credentials">
          <span><b>${s(R.string.usenet_backup_include_credentials)}</b><small>${s(R.string.usenet_backup_include_credentials_description)}</small></span>
        </label>
      </fieldset>
      <button class="btn primary add" id="backupDownload" type="button">${s(R.string.usenet_backup_web_download)}</button>
    </div>
    <div class="backup-section" aria-labelledby="backupImportTitle">
      <h2 id="backupImportTitle">${s(R.string.usenet_backup_import)}</h2>
      <p class="backup-copy" id="backupFileHint">${s(R.string.usenet_backup_web_import_hint)}</p>
      <label for="backupUploadFile">${s(R.string.usenet_backup_phone_file)}</label>
      <input id="backupUploadFile" type="file" accept=".json,application/json" aria-describedby="backupFileHint">
      <button class="btn add" id="backupUpload" type="button" disabled>${s(R.string.usenet_backup_phone_upload)}</button>
    </div>
    <p id="backupStatus" class="status" role="status" aria-live="polite"></p>
  </div>

  <div class="status" id="status"></div>
</div>
<script>
// Keep the token out of the address bar, history and any shared screenshot; the tab still survives a reload.
const fragmentParams = new URLSearchParams(location.hash.slice(1));
const legacyParams = new URLSearchParams(location.search);
let token = fragmentParams.get('t') || legacyParams.get('t');
const addOnOpen = fragmentParams.get('${UsenetSourcesConfigServer.ADD_PARAM}')
  || legacyParams.get('${UsenetSourcesConfigServer.ADD_PARAM}');
try {
  if (token) sessionStorage.setItem('t', token); else token = sessionStorage.getItem('t');
} catch (_) {}
try { history.replaceState(null, '', '/'); } catch (_) {}
token = token || '';
const $ = id => document.getElementById(id);
const statusBox = $('status');
const formatInput = $('addonNameFormat');
const addonNameInput = $('customAddonName');
const formatVariable = $('formatVariable');
const formatExamples = new Map(Array.from(formatVariable.options, option => [option.value, option.dataset.example]));
let sources = { providers: [], indexers: [], addonNameFormat: null };
let editing = { provider: null, indexer: null };

function setStatus(text, error) {
  statusBox.textContent = text || '';
  statusBox.className = error ? 'status error' : 'status';
  // On a phone the status sits below the form's buttons, often off screen.
  if (text) statusBox.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
}
function escapeHtml(value) {
  return String(value ?? '').replace(/[&<>"']/g, ch => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[ch]));
}
async function api(path, body) {
  const res = await fetch(path, {
    method: body ? 'POST' : 'GET',
    headers: Object.assign({ '${UsenetSourcesConfigServer.TOKEN_HEADER}': token }, body ? { 'Content-Type': 'application/json; charset=utf-8' } : {}),
    body: body ? JSON.stringify(body) : undefined
  });
  const data = await res.json().catch(() => ({}));
  if (!res.ok) throw new Error(data.error || '${js(R.string.usenet_phone_unavailable)}');
  return data;
}
function priorityText(p) { return '${js(R.string.usenet_priority_value)}'.replace('%1${'$'}d', p); }
function state(enabled) { return enabled ? '${js(R.string.usenet_source_enabled)}' : '${js(R.string.usenet_source_disabled)}'; }
function render() {
  $('providerList').innerHTML = sources.providers.length ? sources.providers.map((p, i) =>
    '<button class="item" type="button" data-provider="' + i + '"><b>' + escapeHtml(p.name) + '</b><span>' +
    escapeHtml(p.host + ':' + p.port) + ' • ' + p.connections + ' • ' + priorityText(p.priority) + ' • ' + state(p.enabled) +
    '</span></button>').join('') : '<div class="empty">${js(R.string.usenet_phone_none)}</div>';
  $('indexerList').innerHTML = sources.indexers.length ? sources.indexers.map((x, i) =>
    '<button class="item" type="button" data-indexer="' + i + '"><b>' + escapeHtml(x.name) + '</b><span>' +
    escapeHtml((x.endpoint || x.apiUrl).split('?')[0]) + ' • ' + priorityText(x.priority) + ' • ' + state(x.enabled) +
    '</span></button>').join('') : '<div class="empty">${js(R.string.usenet_phone_none)}</div>';
  document.querySelectorAll('[data-provider]').forEach(b => b.onclick = () => openProvider(sources.providers[b.dataset.provider]));
  document.querySelectorAll('[data-indexer]').forEach(b => b.onclick = () => openIndexer(sources.indexers[b.dataset.indexer]));
}
async function load() {
  const next = await api('/api/sources');
  // Saving the formatter sends both labels. Keep edits, not untouched pre-import values.
  if (sources.addonNameFormat === null || formatInput.value === sources.addonNameFormat) formatInput.value = next.addonNameFormat;
  if (sources.customAddonName == null || addonNameInput.value === sources.customAddonName) addonNameInput.value = next.customAddonName;
  sources = next;
  $('formatterFields').disabled = false;
  render();
  previewFormat();
  await loadRanking(true);
}
function previewFormat() {
  const customName = sources.indexers.find(indexer => indexer.enabled)?.name || '${exampleCustomName.js()}';
  const preview = (formatInput.value.trim() || formatInput.placeholder).replace(/\{[^{}]+\}/g, token => {
    if (token === '${UsenetIndexerVariable.CUSTOM_NAME.token}' || token === '$LEGACY_USENET_INDEXER_NAME_TOKEN') {
      return customName;
    }
    return formatExamples.get(token) ?? token;
  }).trim();
  $('formatPreview').textContent = '${js(R.string.usenet_addon_name_preview)}'
    .replace('%1${'$'}s', () => preview || formatExamples.get(formatInput.placeholder));
}
function secretHint(input, saved) {
  input.value = '';
  input.placeholder = saved ? '${js(R.string.usenet_phone_keep_secret)}' : '';
}
function openProvider(p) {
  editing.provider = p ? p.id : null;
  $('providerTitle').textContent = p ? '${js(R.string.usenet_edit_provider)}' : '${js(R.string.usenet_add_provider)}';
  $('pName').value = p ? p.name : '';
  $('pHost').value = p ? p.host : '';
  $('pPort').value = p ? p.port : 563;
  $('pConnections').value = p ? p.connections : 20;
  $('pTls').checked = p ? p.tls : true;
  $('pUser').value = p ? p.username : '';
  secretHint($('pPassword'), p && p.hasPassword);
  $('pPriority').value = p ? p.priority : 1;
  $('providerForm').classList.add('open');
  setStatus('');
  $('pName').focus();
}
function openIndexer(x) {
  editing.indexer = x ? x.id : null;
  $('indexerTitle').textContent = x ? '${js(R.string.usenet_edit_indexer)}' : '${js(R.string.usenet_add_indexer)}';
  $('iName').value = x ? x.name : '';
  $('iUrl').value = x ? x.apiUrl : '';
  $('iPath').value = x ? (x.apiPath || '') : '${DEFAULT_API_PATH}';
  secretHint($('iKey'), x && x.hasKey);
  $('iPriority').value = x ? x.priority : 1;
  $('iFetchLimit').value = x ? (x.fetchResultsLimit ?? -1) : -1;
  $('iSearchMode').value = x?.searchMode || 'AUTO';
  $('iAdvanced').open = false;
  $('iRejectConflicts').checked = x?.rejectConflictingIds ?? true;
  $('iStrictTitle').checked = x?.strictTitleMatching ?? false;
  $('iMovieCats').value = x ? (x.movieCategories || '') : '';
  $('iTvCats').value = x ? (x.tvCategories || '') : '';
  $('iTimeout').value = x ? (x.timeoutSeconds ?? -1) : -1;
  $('iSearchUa').value = x ? (x.searchUserAgent || '') : '';
  $('iDownloadUa').value = x ? (x.downloadUserAgent || '') : '';
  $('indexerForm').classList.add('open');
  setStatus('');
  $('iName').focus();
}
function providerValue() {
  return { id: editing.provider, name: $('pName').value, host: $('pHost').value, port: parseInt($('pPort').value, 10) || 0,
    connections: parseInt($('pConnections').value, 10) || 0, tls: $('pTls').checked, username: $('pUser').value,
    password: $('pPassword').value, priority: parseInt($('pPriority').value, 10) };
}
function indexerValue() {
  return { id: editing.indexer, name: $('iName').value, apiUrl: $('iUrl').value, apiPath: $('iPath').value, apiKey: $('iKey').value,
    priority: parseInt($('iPriority').value, 10), searchMode: $('iSearchMode').value, strictTitleMatching: $('iStrictTitle').checked,
    rejectConflictingIds: $('iRejectConflicts').checked, fetchResultsLimit: parseInt($('iFetchLimit').value, 10),
    movieCategories: $('iMovieCats').value, tvCategories: $('iTvCats').value, timeoutSeconds: parseInt($('iTimeout').value, 10),
    searchUserAgent: $('iSearchUa').value, downloadUserAgent: $('iDownloadUa').value };
}
async function run(button, pending, action) {
  button.disabled = true;
  setStatus(pending);
  try { await action(); }
  catch (e) { setStatus(e.message, true); }
  finally { button.disabled = backupLocksSaves && (button === $('saveRanking') || button === $('saveFormatter')); }
}
$('pTls').onchange = () => {
  const port = $('pPort');
  if (port.value === '119' || port.value === '563') port.value = $('pTls').checked ? 563 : 119;
};
$('testProvider').onclick = e => run(e.target, '${js(R.string.usenet_provider_test_running)}', async () => {
  const r = await api('/api/providers/test', providerValue());
  setStatus(r.message, !r.ok);
});
$('testIndexer').onclick = e => run(e.target, '${js(R.string.usenet_test_running)}', async () => {
  const r = await api('/api/indexers/test', indexerValue());
  setStatus(r.message, !r.ok);
});
$('providerForm').onsubmit = e => {
  e.preventDefault();
  run(e.submitter || e.target, '${js(R.string.web_status_saving)}', async () => {
    const r = await api('/api/providers', providerValue());
    $('providerForm').classList.remove('open');
    await load();
    setStatus(r.message);
  });
};
$('indexerForm').onsubmit = e => {
  e.preventDefault();
  run(e.submitter || e.target, '${js(R.string.web_status_saving)}', async () => {
    const r = await api('/api/indexers', indexerValue());
    $('indexerForm').classList.remove('open');
    await load();
    setStatus(r.message);
  });
};
formatInput.oninput = previewFormat;
formatVariable.onchange = () => {
  const token = formatVariable.value;
  if (!token) return;
  const start = formatInput.selectionStart;
  const end = formatInput.selectionEnd;
  const space = start === formatInput.value.length && /\S$/.test(formatInput.value) ? ' ' : '';
  formatInput.setRangeText(space + token, start, end, 'end');
  formatVariable.value = '';
  previewFormat();
};
$('formatterForm').onsubmit = e => {
  e.preventDefault();
  const button = $('saveFormatter');
  if (button.disabled || $('formatterFields').disabled) return;
  const draft = { addonNameFormat: formatInput.value, customAddonName: addonNameInput.value };
  run(button, '${js(R.string.web_status_saving)}', async () => {
    const result = await api('/api/addon-name-format', draft);
    sources.addonNameFormat = result.addonNameFormat;
    sources.customAddonName = result.customAddonName;
    if (formatInput.value === draft.addonNameFormat) formatInput.value = result.addonNameFormat;
    if (addonNameInput.value === draft.customAddonName) addonNameInput.value = result.customAddonName;
    previewFormat();
    setStatus(result.message);
  });
};
// Keep requests and files in page memory, never in the URL or browser storage.
const backupFile = $('backupUploadFile');
const backupDownload = $('backupDownload');
const backupUpload = $('backupUpload');
const backupScope = $('backupScope');
let backupRequest = null;
let backupBusy = false;
let backupReady = false;
let backupLocksSaves = false;
const backupMaxBytes = ${com.nuvio.tv.core.usenet.UsenetBackup.MAX_FILE_BYTES};
const backupFailed = '${js(R.string.usenet_backup_web_failed)}';

function backupStatus(text, error = false) {
  const box = $('backupStatus');
  box.textContent = text;
  box.className = error ? 'status error' : 'status';
  if (!$('panel-backup').hidden) box.scrollIntoView({ block: 'nearest' });
}
function backupControls() {
  backupUpload.disabled = backupBusy || backupReady || !backupFile.files.length;
  backupFile.disabled = backupBusy || backupReady;
  backupScope.disabled = backupBusy || backupReady;
  backupDownload.disabled = backupBusy;
  backupDownload.textContent = backupReady ? '${js(R.string.usenet_backup_phone_download)}' : '${js(R.string.usenet_backup_web_download)}';
}
async function backupFetch(path, options = {}, request) {
  const headers = { '${UsenetSourcesConfigServer.TOKEN_HEADER}': token, ...options.headers };
  if (request) headers['x-backup-request'] = request;
  const response = await fetch('/api/backup/' + path, { ...options, headers, cache: 'no-store', redirect: 'error' });
  if (!response.ok) throw response;
  return response;
}
function backupError(error) {
  // Do not surface browser-specific network errors or arbitrary response text.
  if (error instanceof Response && error.status === 409) return '${js(R.string.usenet_backup_web_busy)}';
  if (error instanceof Response && error.status === 403) return '${js(R.string.usenet_phone_link_expired)}';
  return backupFailed;
}
function backupLockSaves(locked) {
  // The TV may have committed the import already, even before our next status poll.
  backupLocksSaves = locked;
  $('saveRanking').disabled = locked;
  $('saveFormatter').disabled = locked;
}
async function backupWait(request, importing) {
  // TV approval and any passphrase take place on the TV while this page waits.
  while (backupRequest === request) {
    await new Promise(resolve => setTimeout(resolve, 1250));
    const { status } = await (await backupFetch('status', {}, request)).json();
    if (status === 'waiting') continue;
    if (status === 'ready') {
      backupReady = true;
      backupStatus('${js(R.string.usenet_backup_web_ready)}');
    } else {
      backupRequest = null;
      if (importing && status === 'imported') {
        try {
          await load();
        } catch (_) {
          backupStatus('${js(R.string.usenet_backup_imported)} ${js(R.string.usenet_backup_web_refresh_failed)}', true);
          return;
        }
      }
      if (importing) backupLockSaves(false);
      if (status === 'imported') {
        backupStatus('${js(R.string.usenet_backup_imported)}');
      } else if (status === 'canceled') {
        backupStatus('${js(R.string.usenet_backup_web_canceled)}');
      } else {
        throw new Error(backupFailed);
      }
    }
    return;
  }
}
async function backupStart(path, options, pending) {
  if (backupBusy || backupReady) return;
  backupBusy = true;
  const importing = path === 'import';
  const button = importing ? backupUpload : backupDownload;
  button.insertAdjacentElement('afterend', $('backupStatus'));
  backupControls();
  backupStatus(pending);
  try {
    const { requestId } = await (await backupFetch(path, options)).json();
    if (typeof requestId !== 'string' || requestId.length !== 32 || /[^0-9a-f]/.test(requestId)) throw new Error(backupFailed);
    backupRequest = requestId;
    if (importing) {
      backupFile.value = '';
      backupLockSaves(true);
    }
    await backupWait(requestId, importing);
  } catch (error) {
    backupRequest = null;
    const hint = backupLocksSaves ? ' ${js(R.string.usenet_backup_web_refresh_failed)}' : '';
    backupStatus(backupError(error) + hint, true);
  } finally {
    backupBusy = false;
    backupControls();
  }
}
backupFile.onchange = backupControls;
backupUpload.onclick = () => {
  const file = backupFile.files[0];
  if (!file || file.size < 1 || file.size > backupMaxBytes) {
    backupStatus('${js(R.string.usenet_backup_phone_size)}', true);
    return;
  }
  backupStart('import', { method: 'POST', headers: { 'Content-Type': 'application/octet-stream' }, body: file },
    '${js(R.string.usenet_backup_web_wait_import)}');
};
backupDownload.onclick = async () => {
  if (backupBusy) return;
  if (!backupReady) {
    const include = backupScope.querySelector('input:checked').value === 'credentials';
    backupStart(include ? 'export/credentials' : 'export/settings', { method: 'POST' },
      include ? '${js(R.string.usenet_backup_web_wait_credentials)}' : '${js(R.string.usenet_backup_web_wait_export)}');
    return;
  }
  backupBusy = true;
  backupControls();
  try {
    const blob = await (await backupFetch('download', {}, backupRequest)).blob();
    const url = URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.href = url;
    link.download = 'nuvio-usenet.json';
    document.body.append(link);
    link.click();
    link.remove();
    setTimeout(() => URL.revokeObjectURL(url), 30000);
    backupStatus('${js(R.string.usenet_backup_phone_download_done)}');
  } catch (error) {
    backupStatus(backupError(error), true);
  } finally {
    backupBusy = false;
    backupReady = false;
    backupRequest = null;
    backupControls();
  }
};
document.querySelectorAll('[data-cancel]').forEach(b => b.onclick = () => { b.closest('form').classList.remove('open'); setStatus(''); });
$('addProvider').onclick = () => openProvider(null);
$('addIndexer').onclick = () => openIndexer(null);
document.querySelectorAll('.tab').forEach(tab => tab.onclick = () => {
  document.querySelectorAll('.tab').forEach(t => t.classList.toggle('active', t === tab));
  document.querySelectorAll('.tab').forEach(item => {
    $('panel-' + item.dataset.tab).hidden = item !== tab;
  });
  setStatus('');
});
${UsenetRankingWebPage.script(context)}
load().then(() => {
  if (addOnOpen === '${UsenetSourcesConfigServer.ADD_PROVIDER}') openProvider(null);
  if (addOnOpen === '${UsenetSourcesConfigServer.ADD_INDEXER}') { document.querySelector('.tab[data-tab="indexers"]').click(); openIndexer(null); }
  if (addOnOpen === '${UsenetSourcesConfigServer.OPEN_RANKING}') document.querySelector('.tab[data-tab="ranking"]').click();
}).catch(e => setStatus(e.message, true));
</script>
${WebPageDirection.AUTO_DIRECTION_SCRIPT}
</body>
</html>
""".trimIndent()
    }

    private fun String.html(): String =
        replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

    private fun String.js(): String =
        replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n").replace("<", "\\x3c")
}

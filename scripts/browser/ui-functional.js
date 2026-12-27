/* Lumen E-Bank - browser functional pass (MUTATING).
 *
 * Drives the real Angular portal in headless Chrome:
 *   - unauthenticated root -> /login (auth guard)
 *   - Amina signs in through the Keycloak login page (Authorization Code + PKCE)
 *   - role guard: a CLIENT visiting /app/advisor is redirected to /app/overview
 *   - the Angular wizard (amount -> duration -> review -> confirm) deposits a WEB request
 *   - the Telegram Sandbox chat runs APPLY -> 15,000 MAD -> 24 months -> CONFIRM and the bot
 *     calls the MCP tool (no reference exists before CONFIRM)
 *   - the new requests appear in "My requests" and the detail page
 *   - Amina's notifications already include the evidence decision (from demo-flow.ps1)
 *   - Nadia signs in, the ADVISOR guard redirects /app/overview -> /app/advisor
 *   - the event timeline drawer shows the 2 Kafka-projected events of the evidence Telegram request
 *   - the advisor decides the wizard request from the modal; KPIs update
 *   - the event ledger page lists events for the new reference
 *   - Amina signs back in and receives the new ACCEPTED notification with the modal reason
 *
 * Because it creates 2 requests and decides 1, run it on a disposable stack state and re-run the
 * documentation sequence (see README "Verification") for pristine evidence.
 *
 * Prerequisites:
 *   - stack started (scripts\start-stack.ps1 or docker compose up -d --wait)
 *   - docs/evidence/demo-refs.json written by scripts/demo-flow.ps1
 *   - playwright-core installed here (npm install --no-save) and Chrome/Chromium available
 *
 * Run:  node ui-functional.js
 * Env:  LUMEN_CHROME (browser executable), LUMEN_BASE_URL (default http://localhost:4200)
 */
const { chromium } = require('playwright-core');
const fs = require('fs');
const os = require('os');
const path = require('path');
const assert = require('assert');

const CHROME = process.env.LUMEN_CHROME || 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe';
const BASE = (process.env.LUMEN_BASE_URL || 'http://localhost:4200').replace(/\/+$/, '');
const PROJECT = path.resolve(__dirname, '..', '..');
const EVIDENCE = path.join(PROJECT, 'docs', 'evidence');
const stripBom = (s) => s.replace(/^\uFEFF/, '');
const refs = JSON.parse(stripBom(fs.readFileSync(path.join(EVIDENCE, 'demo-refs.json'), 'utf8')));

// Context from the evidence run: a request accepted by the advisor (2 events projected) and a pending seed.
const preAcceptedRef = refs.telegramDecision.reference;
const preAcceptedReason = refs.telegramDecision.reason;
const seededPendingRef = refs.amina.webReference;

const results = [];
const consoleErrors = [];
let passed = 0;
function ok(msg) { passed++; results.push(`[PASS] ${msg}`); console.log(`[PASS] ${msg}`); }
function info(msg) { results.push(`       ${msg}`); console.log(`       ${msg}`); }
async function step(name, fn) {
  process.stdout.write(`- ${name} ... `);
  try { const r = await fn(); console.log('ok'); return r; }
  catch (e) { console.log('FAILED'); throw new Error(`Step "${name}" failed: ${e.message}`); }
}

const REF = /LB-CR-[A-Z0-9]{6}/;

async function login(page, username, password) {
  await page.waitForSelector('button.sso-btn', { timeout: 25000 });
  await page.click('button.sso-btn');
  await page.waitForSelector('input[name="username"], #username', { timeout: 30000 });
  await page.fill('input[name="username"], #username', username);
  await page.fill('input[name="password"], #password', password);
  await page.click('#kc-login');
  await page.waitForURL(/localhost:4200\/app\/(overview|advisor)/, { timeout: 40000 });
  await page.waitForLoadState('networkidle').catch(() => {});
}

async function signOut(page) {
  await page.click('.signout-top');
  await page.waitForURL(/localhost:4200\/login/, { timeout: 40000 });
  await page.waitForLoadState('networkidle').catch(() => {});
}

async function kpi(page, key) {
  const sel = `.kpi-card.${key} strong.kpi-value`;
  await page.waitForSelector(sel, { timeout: 20000 });
  return (await page.locator(sel).first().innerText()).trim();
}

(async () => {
  fs.mkdirSync(EVIDENCE, { recursive: true });
  const browser = await chromium.launch({ executablePath: CHROME, headless: true });
  const context = await browser.newContext({ viewport: { width: 1440, height: 920 }, deviceScaleFactor: 1 });
  const page = await context.newPage();
  page.on('console', (msg) => { if (msg.type() === 'error') consoleErrors.push(`console: ${msg.text()}`); });
  page.on('pageerror', (err) => consoleErrors.push(`pageerror: ${err.message}`));
  page.on('requestfailed', (req) => {
    const u = req.url();
    const f = req.failure()?.errorText || '';
    if (u.includes('favicon') || f.includes('ERR_ABORTED')) return; // in-flight GETs cancelled by navigation
    consoleErrors.push(`requestfailed: ${req.method()} ${u} ${f}`);
  });

  const startedAt = new Date().toISOString();
  try {
    // ---------------------------------------------------------------- landing & guards
    await step('unauthenticated root redirects to /login', async () => {
      await page.goto(BASE + '/', { waitUntil: 'domcontentloaded' });
      await page.waitForURL('**/login', { timeout: 30000 });
      await page.waitForSelector('button.sso-btn', { timeout: 25000 });
      ok('Unauthenticated visit to / is redirected to /login (auth guard)');
    });

    // ---------------------------------------------------------------- Amina login
    await step('Amina signs in through Keycloak (Authorization Code + PKCE)', async () => {
      await login(page, 'amina.client', 'Amina2026!');
      await page.waitForSelector('text=Total requests', { timeout: 25000 });
      const sidebar = await page.locator('.sidebar-user').innerText();
      assert(sidebar.includes('amina.client'), 'sidebar should show amina.client');
      ok('Amina authenticated through the Keycloak login page and landed on /app/overview');
    });

    await step('client cannot open the advisor desk route', async () => {
      await page.goto(BASE + '/app/advisor', { waitUntil: 'domcontentloaded' });
      await page.waitForURL('**/app/overview', { timeout: 20000 });
      ok('Route guard: a CLIENT visiting /app/advisor is redirected back to /app/overview');
    });

    // ---------------------------------------------------------------- Web wizard
    const uiWebRef = await step('Amina submits a WEB request through the Angular wizard', async () => {
      await page.goto(BASE + '/app/requests/new', { waitUntil: 'domcontentloaded' });
      await page.waitForSelector('#amount', { timeout: 25000 });
      await page.fill('#amount', '25000');
      await page.getByRole('button', { name: /Continue to duration/ }).click();
      await page.waitForSelector('text=Over how many months?', { timeout: 15000 });
      await page.getByRole('button', { name: '24 months', exact: true }).click();
      await page.getByRole('button', { name: /Review request/ }).click();
      await page.waitForSelector('text=Review & confirm', { timeout: 15000 });
      await page.locator('[role="checkbox"]').click();
      await page.getByRole('button', { name: /Confirm & deposit request/ }).click();
      await page.waitForSelector('.success-card .reference-code', { timeout: 25000 });
      const ref = (await page.locator('.success-card .reference-code').innerText()).trim();
      assert(REF.test(ref), 'reference should look like LB-CR-XXXXXX, got: ' + ref);
      const card = await page.locator('.success-card').innerText();
      assert(/Pending/i.test(card), 'success card should show PENDING status');
      assert(/25,000/.test(card) && /24 months/.test(card), 'success card should show amount and duration');
      ok(`Wizard deposited WEB request ${ref} (25,000 MAD / 24 months, PENDING) and showed the reference`);
      return ref;
    });

    await step('new request appears in My requests and in its detail page', async () => {
      await page.goto(BASE + '/app/requests', { waitUntil: 'domcontentloaded' });
      await page.waitForSelector('text=My requests', { timeout: 20000 });
      await page.waitForFunction((ref) => document.body.innerText.includes(ref), uiWebRef, { timeout: 20000 });
      await page.goto(`${BASE}/app/requests/${uiWebRef}`, { waitUntil: 'domcontentloaded' });
      await page.waitForFunction((ref) => document.querySelector('h2')?.textContent?.includes(ref), uiWebRef, { timeout: 20000 });
      const text = await page.locator('main').innerText();
      assert(/PENDING/.test(text), 'detail page should show PENDING');
      ok(`Request ${uiWebRef} is listed in My requests and opens in the detail page (PENDING)`);
    });

    // ---------------------------------------------------------------- Telegram sandbox live
    const uiTgRef = await step('Amina submits a second request from the Telegram Sandbox chat (bot -> MCP -> credit)', async () => {
      await page.goto(BASE + '/app/telegram', { waitUntil: 'domcontentloaded' });
      await page.waitForSelector('text=Telegram is connected', { timeout: 25000 });
      await page.waitForFunction(() => document.querySelector('#sandbox-messages')?.innerText.includes('Welcome back, amina.client'), null, { timeout: 20000 });
      await page.locator('.composer-input').fill('APPLY');
      await page.locator('.composer-input').press('Enter');
      await page.waitForFunction(() => document.querySelector('#sandbox-messages')?.innerText.includes('What amount would you like to finance'), null, { timeout: 20000 });
      await page.getByRole('button', { name: '15,000 MAD', exact: true }).click();
      await page.waitForFunction(() => document.querySelector('#sandbox-messages')?.innerText.includes('Over how many months would you like to repay'), null, { timeout: 20000 });
      await page.getByRole('button', { name: '24 months', exact: true }).click();
      await page.waitForFunction(() => document.querySelector('#sandbox-messages')?.innerText.includes('Here is your credit request summary'), null, { timeout: 20000 });
      const beforeConfirm = await page.locator('#sandbox-messages').innerText();
      assert(!REF.test(beforeConfirm), 'no reference should exist before CONFIRM');
      await page.getByRole('button', { name: 'CONFIRM', exact: true }).click();
      await page.waitForSelector('.created-bar', { timeout: 25000 });
      const bar = await page.locator('.created-bar').innerText();
      const m = bar.match(REF);
      assert(m, 'created bar should contain a reference, got: ' + bar);
      assert(/deposited from Telegram/.test(bar), 'created bar should confirm the Telegram channel');
      ok(`Sandbox chat: summary shown, NO reference before CONFIRM, then CONFIRM returned ${m[0]} through MCP`);
      return m[0];
    });

    await step('Telegram request is visible in My requests', async () => {
      await page.goto(BASE + '/app/requests', { waitUntil: 'domcontentloaded' });
      await page.waitForFunction((ref) => document.body.innerText.includes(ref), uiTgRef, { timeout: 20000 });
      ok(`Telegram request ${uiTgRef} appears in Amina's Angular space beside her web requests`);
    });

    // ---------------------------------------------------------------- Notifications
    await step('Amina sees the earlier Kafka-processed decision notification', async () => {
      await page.goto(BASE + '/app/notifications', { waitUntil: 'domcontentloaded' });
      await page.waitForSelector('.note-item', { timeout: 25000 });
      await page.waitForFunction((ref) => document.querySelector('.note-list')?.innerText.includes(ref), preAcceptedRef, { timeout: 15000 });
      const text = await page.locator('.note-list').innerText();
      assert(text.includes(preAcceptedReason), 'notification should contain the advisor reason');
      assert(/ACCEPTED/i.test(text), 'notification should be an acceptance');
      ok(`Notifications page shows the ACCEPTED notification for ${preAcceptedRef} with the advisor reason`);
    });

    await step('Amina signs out (Keycloak logout)', async () => {
      await signOut(page);
      await page.waitForSelector('button.sso-btn', { timeout: 20000 });
      ok('Sign out returns to /login');
    });

    // ---------------------------------------------------------------- Advisor
    await step('Nadia signs in and lands on the advisor desk', async () => {
      await login(page, 'nadia.advisor', 'Nadia2026!');
      await page.waitForURL('**/app/advisor', { timeout: 20000 });
      await page.waitForSelector('.queue-row', { timeout: 25000 });
      await page.waitForSelector('.kpi-card.total strong.kpi-value', { timeout: 20000 });
      const sidebar = await page.locator('.sidebar-user').innerText();
      assert(sidebar.includes('nadia.advisor'), 'sidebar should show nadia.advisor');
      ok('Nadia authenticated through Keycloak and landed on /app/advisor');
    });

    await step('advisor cannot open the client space route', async () => {
      await page.goto(BASE + '/app/overview', { waitUntil: 'domcontentloaded' });
      await page.waitForURL('**/app/advisor', { timeout: 20000 });
      ok('Route guard: an ADVISOR visiting /app/overview is redirected back to /app/advisor');
    });

    const kpiBefore = await step('read dashboard KPIs and queue', async () => {
      await page.goto(BASE + '/app/advisor', { waitUntil: 'domcontentloaded' });
      await page.waitForSelector('.kpi-card.total strong.kpi-value', { timeout: 25000 });
      await page.waitForSelector('.queue-row', { timeout: 25000 });
      const k = {
        total: Number(await kpi(page, 'total')),
        pending: Number(await kpi(page, 'pending')),
        accepted: Number(await kpi(page, 'accepted')),
        refused: Number(await kpi(page, 'refused')),
        processed: Number(await kpi(page, 'processed')),
        delay: await kpi(page, 'delay'),
      };
      info(`advisor KPIs before the modal decision: ${JSON.stringify(k)}`);
      assert(k.total >= 8, `expected at least 8 requests after the 2 UI submissions, got ${k.total}`);
      assert(k.processed === k.accepted + k.refused, 'processed must equal accepted + refused');
      const rowText = await page.locator('.queue-list').innerText();
      assert(rowText.includes(uiWebRef) && rowText.includes(uiTgRef), 'pending queue should contain both UI requests');
      assert(rowText.includes(seededPendingRef), `pending queue should contain the seeded pending request ${seededPendingRef}`);
      ok(`Advisor desk shows total=${k.total}, pending=${k.pending}, accepted=${k.accepted}, refused=${k.refused}, processed=${k.processed}, avg delay=${k.delay}`);
      return k;
    });

    await step(`timeline drawer shows the 2 Kafka-projected events of ${preAcceptedRef}`, async () => {
      await page.getByRole('tab', { name: /All/ }).click();
      await page.waitForSelector('li.queue-row', { timeout: 15000 });
      const target = page.locator('li.queue-row', { hasText: preAcceptedRef }).first();
      await target.locator('button.timeline-btn').click();
      await page.waitForSelector('aside.drawer', { timeout: 20000 });
      await page.waitForFunction(() => {
        const d = document.querySelector('aside.drawer');
        return d && d.innerText.includes('Request deposited') && d.innerText.includes('Advisor decision recorded') && d.innerText.includes('2 events applied');
      }, null, { timeout: 20000 });
      const drawer = await page.locator('aside.drawer').innerText();
      assert(drawer.includes(preAcceptedReason), 'timeline should include the decision reason');
      assert(drawer.includes('Projected'), 'timeline should show projected timestamps');
      assert(/event [0-9a-f]{8}/.test(drawer), 'timeline should show short event IDs');
      ok('Timeline drawer lists 2 projected events (Request deposited + Advisor decision recorded) with event IDs and the advisor reason');
      await page.locator('aside.drawer button[aria-label="Close timeline"]').click();
      await page.waitForSelector('aside.drawer', { state: 'detached', timeout: 10000 });
    });

    const modalReason = 'Browser check: stable income, approved by advisor via Angular modal.';
    await step('advisor decides the wizard-created request from the modal', async () => {
      await page.getByRole('tab', { name: /Pending/ }).click();
      await page.waitForSelector('li.queue-row', { timeout: 15000 });
      const row = page.locator('li.queue-row', { hasText: uiWebRef }).first();
      await row.getByRole('button', { name: /Review & decide/ }).click();
      await page.waitForSelector('.modal.decision-modal', { timeout: 15000 });
      await page.locator('.modal .choice.accept').click();
      await page.fill('#decision-reason', modalReason);
      await page.locator('.modal .modal-foot button.btn-emerald').click();
      await page.waitForSelector('.modal.decision-modal', { state: 'detached', timeout: 25000 });
      await page.waitForFunction((ref) => !document.querySelector('.queue-list')?.innerText.includes(ref), uiWebRef, { timeout: 20000 });
      await page.waitForFunction((prev) => {
        const el = document.querySelector('.kpi-card.accepted strong.kpi-value');
        return el && Number(el.textContent.trim()) === prev;
      }, kpiBefore.accepted + 1, { timeout: 25000 });
      const accepted = Number(await kpi(page, 'accepted'));
      const pending = Number(await kpi(page, 'pending'));
      assert(accepted === kpiBefore.accepted + 1, 'accepted should increment by 1');
      assert(pending === kpiBefore.pending - 1, 'pending should decrement by 1');
      ok(`Decision recorded from the modal: ${uiWebRef} left the PENDING queue, KPIs accepted=${accepted}, pending=${pending}`);
    });

    await step('event ledger page lists events and explainer cards', async () => {
      await page.goto(BASE + '/app/advisor/events', { waitUntil: 'domcontentloaded' });
      await page.waitForSelector('table tbody tr', { timeout: 25000 });
      await page.waitForFunction((ref) => document.querySelector('main')?.innerText.includes(ref), uiWebRef, { timeout: 15000 });
      const text = await page.locator('main').innerText();
      assert(text.includes('Event ledger'), 'page title');
      assert(/Replaying an event changes nothing twice/.test(text), 'replay explainer card should be visible');
      assert(/Stopping a consumer loses nothing/.test(text), 'restart explainer card should be visible');
      ok('Event ledger lists the new event of the wizard request and shows the replay / restart explainer cards');
    });

    await step('Nadia signs out', async () => {
      await signOut(page);
      await page.waitForSelector('button.sso-btn', { timeout: 20000 });
      ok('Advisor signed out');
    });

    // ---------------------------------------------------------------- Amina sees the decision produced through the UI
    await step('Amina sees the new ACCEPTED notification end-to-end', async () => {
      await login(page, 'amina.client', 'Amina2026!');
      assert(page.url().includes('/app/overview'), 'Amina should land on overview');
      let found = false;
      for (let i = 0; i < 15 && !found; i++) {
        await page.goto(BASE + '/app/notifications', { waitUntil: 'domcontentloaded' });
        await page.waitForSelector('.note-item, .empty-state', { timeout: 20000 });
        const text = await page.locator('main').innerText();
        if (text.includes(uiWebRef) && text.includes('Browser check: stable income')) { found = true; break; }
        await page.waitForTimeout(1200);
      }
      assert(found, `notification for ${uiWebRef} with the modal reason should appear`);
      ok(`Notification for ${uiWebRef} reached Amina's inbox with the reason typed in the advisor modal`);
    });

    await step('Amina signs out for the final time', async () => {
      await signOut(page);
      await page.waitForSelector('button.sso-btn', { timeout: 20000 });
      ok('Final sign out completed; back on /login');
    });

    await browser.close();

    const finishedAt = new Date().toISOString();
    const summary = { startedAt, finishedAt, baseUrl: BASE, checksPassed: passed, uiWebRef, uiTgRef, consoleErrors, results };
    fs.writeFileSync(path.join(EVIDENCE, 'browser-functional-pass.json'), JSON.stringify(summary, null, 2));

    const lines = [];
    lines.push('Lumen E-Bank - browser functional pass (real Keycloak OIDC login, Angular portal, Telegram Sandbox, MCP)');
    lines.push(`Started : ${startedAt}`);
    lines.push(`Finished: ${finishedAt}`);
    lines.push(`Portal  : ${BASE}   (headless Chrome via playwright-core, viewport 1440x920)`);
    lines.push('');
    lines.push(`Evidence context: decision request=${preAcceptedRef}, seeded pending request=${seededPendingRef}`);
    lines.push('');
    for (const r of results) lines.push(r);
    lines.push('');
    lines.push(`References created by this pass`);
    lines.push(`  Angular wizard request  : ${uiWebRef}  (25,000 MAD / 24 months, WEB, accepted from the advisor modal)`);
    lines.push(`  Telegram sandbox request: ${uiTgRef}  (15,000 MAD / 24 months, TELEGRAM via MCP, left PENDING)`);
    lines.push('');
    lines.push(`RESULT: ${passed} checks passed - ${consoleErrors.length} console/network errors`);
    fs.writeFileSync(path.join(EVIDENCE, 'browser-functional-pass.txt'), lines.join('\r\n') + '\r\n');

    console.log(`\nFUNCTIONAL PASS COMPLETE - ${passed} checks passed, ${consoleErrors.length} console/network errors`);
    if (consoleErrors.length) console.log(consoleErrors.join('\n'));
    process.exit(consoleErrors.length ? 2 : 0);
  } catch (e) {
    console.error('\nERROR:', e.message);
    try {
      const failShot = path.join(os.tmpdir(), 'lumen-functional-failure.png');
      await page.screenshot({ path: failShot });
      console.error('Failure screenshot:', failShot, '\nURL:', page.url());
    } catch {}
    if (consoleErrors.length) console.error('Browser errors:\n' + consoleErrors.join('\n'));
    fs.writeFileSync(path.join(EVIDENCE, 'browser-functional-pass.json'), JSON.stringify({ startedAt, checksPassed: passed, results, consoleErrors, error: e.message }, null, 2));
    await browser.close();
    process.exit(1);
  }
})();

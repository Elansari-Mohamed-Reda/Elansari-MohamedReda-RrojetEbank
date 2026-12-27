/* Lumen E-Bank - documentation screenshot pass (NON-MUTATING).
 *
 * Captures the 13 screenshots in docs/screenshots from the running Docker Compose stack:
 *   01-login, 02-client-overview, 03-new-request-wizard, 04-my-requests, 05-request-detail,
 *   06-telegram-channel, 06b-telegram-composer, 06c-telegram-awaiting-confirm, 07-notifications,
 *   08-advisor-desk, 09-decision-modal, 10-timeline-drawer, 11-event-ledger
 *
 * Nothing is submitted, decided, marked read or unlinked: the wizard is left on the review step, the
 * advisor modal is cancelled, drawers are closed, and the Telegram chats are rendered from
 * localStorage seeded with the sandbox transcript captured by scripts/demo-flow.ps1 in
 * docs/evidence/telegram-transcript.json.
 *
 * Prerequisites:
 *   - stack started and documented in the "pristine" state:
 *       scripts/stop-stack.ps1 -Reset ; scripts/start-stack.ps1 ; scripts/demo-flow.ps1 ;
 *       scripts/verify-kafka-resilience.ps1   (or at least scripts/demo-flow.ps1)
 *   - playwright-core installed here (npm install --no-save) and Chrome/Chromium available
 *
 * Run:  node ui-screenshots.js
 * Env:  LUMEN_CHROME (browser executable), LUMEN_BASE_URL (default http://localhost:4200)
 */
const { chromium } = require('playwright-core');
const fs = require('fs');
const os = require('os');
const path = require('path');

const CHROME = process.env.LUMEN_CHROME || 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe';
const BASE = (process.env.LUMEN_BASE_URL || 'http://localhost:4200').replace(/\/+$/, '');
const PROJECT = path.resolve(__dirname, '..', '..');
const EVIDENCE = path.join(PROJECT, 'docs', 'evidence');
const OUT = path.join(PROJECT, 'docs', 'screenshots');
fs.mkdirSync(OUT, { recursive: true });
fs.mkdirSync(EVIDENCE, { recursive: true });

const stripBom = (s) => s.replace(/^\uFEFF/, '');
const refs = JSON.parse(stripBom(fs.readFileSync(path.join(EVIDENCE, 'demo-refs.json'), 'utf8')));
const transcript = JSON.parse(stripBom(fs.readFileSync(path.join(EVIDENCE, 'telegram-transcript.json'), 'utf8')));

const aminaChatId = refs.amina.sandboxChatId;
const tgReference = refs.amina.telegramReference; // accepted via advisor decision, 2 projected events
const pendingWebReference = refs.amina.webReference; // still PENDING
const settledReference = refs.amina.seededWebAccepted; // seeded WEB request, ACCEPTED

// Build the sandbox chat history exactly from the transcript captured during demo-flow.ps1.
const aminaTurns = transcript.turns.filter((t) => t.chatId === aminaChatId);
const seedMessages = [];
let seq = 0;
for (const turn of aminaTurns) {
  const at = turn.repliedAt || new Date().toISOString();
  seedMessages.push({ id: `seed-${++seq}`, from: 'user', text: turn.text, at });
  for (const reply of turn.replies || []) {
    seedMessages.push({ id: `seed-${++seq}`, from: 'bot', text: reply, at });
  }
}
const seedStoredChat = { messages: seedMessages, state: 'IDLE', lastReference: tgReference };

// Youssef's chat, stopped just before the final CONFIRM: the summary + CONFIRM/CANCEL quick replies
// demonstrate that nothing is submitted until the client explicitly confirms.
const youssefChatId = refs.youssef.sandboxChatId;
const youssefTurns = transcript.turns.filter((t) => t.chatId === youssefChatId);
const lastConfirmIndex = youssefTurns.map((t) => t.text).lastIndexOf('CONFIRM');
const youssefPreConfirmTurns = youssefTurns.slice(0, lastConfirmIndex);
const youssefMessages = [];
seq = 0;
for (const turn of youssefPreConfirmTurns) {
  const at = turn.repliedAt || new Date().toISOString();
  youssefMessages.push({ id: `seed-y${++seq}`, from: 'user', text: turn.text, at });
  for (const reply of turn.replies || []) {
    youssefMessages.push({ id: `seed-y${++seq}`, from: 'bot', text: reply, at });
  }
}
const youssefStoredChat = {
  messages: youssefMessages,
  state: youssefPreConfirmTurns[youssefPreConfirmTurns.length - 1]?.state || 'AWAITING_CONFIRMATION',
  lastReference: null,
};

const results = { startedAt: new Date().toISOString(), baseUrl: BASE, screenshots: [], consoleErrors: [] };
const consoleErrors = results.consoleErrors;

function attachErrorHooks(page) {
  page.on('console', (msg) => {
    if (msg.type() === 'error') consoleErrors.push(`console: ${msg.text()}`);
  });
  page.on('pageerror', (err) => consoleErrors.push(`pageerror: ${err.message}`));
  page.on('requestfailed', (req) => {
    const u = req.url();
    const f = req.failure()?.errorText || '';
    if (u.includes('favicon') || f.includes('ERR_ABORTED')) return; // in-flight GETs cancelled by navigation
    consoleErrors.push(`requestfailed: ${req.method()} ${u} ${f}`);
  });
}

async function settle(page, ms = 650) {
  await page.waitForLoadState('networkidle', { timeout: 15000 }).catch(() => {});
  await page.waitForTimeout(ms);
}

async function shot(page, name, opts = {}) {
  const file = path.join(OUT, name);
  await page.screenshot({ path: file, fullPage: false, ...opts });
  const size = fs.statSync(file).size;
  results.screenshots.push({ file: `docs/screenshots/${name}`, bytes: size });
  console.log(`  [shot] ${name} (${(size / 1024).toFixed(0)} KB)`);
}

async function login(page, username, password) {
  await page.waitForSelector('button.sso-btn', { timeout: 25000 });
  await page.click('button.sso-btn');
  await page.waitForSelector('input[name="username"], #username', { timeout: 30000 });
  await page.fill('input[name="username"], #username', username);
  await page.fill('input[name="password"], #password', password);
  await page.click('#kc-login');
  await page.waitForURL(/localhost:4200\/app\/(overview|advisor)/, { timeout: 40000 });
  await settle(page, 500);
}

async function signOut(page) {
  await page.click('.signout-top');
  await page.waitForURL('**/login', { timeout: 40000 });
  await page.waitForSelector('button.sso-btn', { timeout: 25000 });
  await settle(page, 350);
}

(async () => {
  const browser = await chromium.launch({ executablePath: CHROME, headless: true });
  const context = await browser.newContext({
    viewport: { width: 1440, height: 920 },
    deviceScaleFactor: 1.5,
    locale: 'en-US',
    timezoneId: 'Africa/Casablanca',
  });
  const page = await context.newPage();
  attachErrorHooks(page);

  try {
    // ------------------------------------------------------------------ 01 login
    console.log('- login page');
    await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('button.sso-btn', { timeout: 25000 });
    await page.evaluate(() => document.fonts && document.fonts.ready);
    // Seed the sandbox chat history for Amina before she signs in (localStorage only, nothing sent).
    await page.evaluate(
      ([key, value]) => window.localStorage.setItem(key, JSON.stringify(value)),
      [`lumen.sandbox.history.${aminaChatId}`, seedStoredChat]
    );
    await settle(page, 500);
    await shot(page, '01-login.png');

    // ------------------------------------------------------------------ Amina: client space
    console.log('- Amina signs in');
    await login(page, 'amina.client', 'Amina2026!');
    await page.waitForSelector('.stat-card', { timeout: 25000 });
    await settle(page, 900);
    await shot(page, '02-client-overview.png');

    console.log('- wizard review step');
    await page.goto(BASE + '/app/requests/new', { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('#amount', { timeout: 25000 });
    await page.fill('#amount', '25000');
    await page.getByRole('button', { name: /Continue to duration/ }).click();
    await page.waitForSelector('text=Over how many months?', { timeout: 15000 });
    await page.getByRole('button', { name: '24 months', exact: true }).click();
    await page.getByRole('button', { name: /Review request/ }).click();
    await page.waitForSelector('text=Review & confirm', { timeout: 15000 });
    await page.locator('[role="checkbox"]').click();
    await settle(page, 450);
    await shot(page, '03-new-request-wizard.png');

    console.log('- my requests');
    await page.goto(BASE + '/app/requests', { waitUntil: 'domcontentloaded' });
    await page.waitForFunction(
      (refsNeeded) => refsNeeded.every((r) => document.body.innerText.includes(r)),
      [tgReference, pendingWebReference, settledReference],
      { timeout: 25000 }
    );
    await settle(page, 700);
    await shot(page, '04-my-requests.png');

    console.log('- request detail (accepted Telegram request)');
    await page.goto(`${BASE}/app/requests/${tgReference}`, { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('.decision-panel', { timeout: 25000 });
    await page.waitForFunction(
      ([ref, reason]) => document.body.innerText.includes(ref) && document.body.innerText.includes(reason),
      [tgReference, refs.telegramDecision.reason],
      { timeout: 20000 }
    );
    await settle(page, 700);
    await shot(page, '05-request-detail.png');

    console.log('- telegram channel with seeded transcript');
    await page.goto(BASE + '/app/telegram', { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('text=Telegram is connected', { timeout: 25000 });
    await page.waitForFunction(
      (expected) => document.querySelectorAll('#sandbox-messages .msg-bubble:not(.typing)').length >= expected,
      seedMessages.length,
      { timeout: 20000 }
    );
    await page.waitForSelector('.created-bar', { timeout: 15000 });
    await settle(page, 1100);
    await shot(page, '06-telegram-channel.png');

    // Same page scrolled down: created bar, quick replies and composer.
    await page.evaluate(() => window.scrollTo(0, document.documentElement.scrollHeight));
    await page.waitForTimeout(500);
    await shot(page, '06b-telegram-composer.png');

    console.log('- notifications');
    await page.goto(BASE + '/app/notifications', { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('.note-item', { timeout: 25000 });
    await settle(page, 700);
    await shot(page, '07-notifications.png');

    await signOut(page);
    results.screenshots.push({ marker: 'signed out Amina' });

    // ------------------------------------------------------------------ Youssef: explicit confirmation step
    console.log('- Youssef signs in (chat paused before CONFIRM)');
    await page.evaluate(
      ([key, value]) => window.localStorage.setItem(key, JSON.stringify(value)),
      [`lumen.sandbox.history.${youssefChatId}`, youssefStoredChat]
    );
    await login(page, 'youssef.client', 'Youssef2026!');
    await page.goto(BASE + '/app/telegram', { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('text=Telegram is connected', { timeout: 25000 });
    await page.waitForFunction(
      (expected) => document.querySelectorAll('#sandbox-messages .msg-bubble:not(.typing)').length >= expected,
      youssefMessages.length,
      { timeout: 20000 }
    );
    await page.waitForFunction(
      () => {
        const chips = Array.from(document.querySelectorAll('.quick-chip')).map((c) => c.innerText.trim());
        return chips.includes('CONFIRM') && chips.includes('CANCEL') && !document.querySelector('.created-bar');
      },
      null,
      { timeout: 15000 }
    );
    await settle(page, 700);
    // Scroll to the summary + CONFIRM / CANCEL quick replies and composer.
    await page.evaluate(() => window.scrollTo(0, document.documentElement.scrollHeight));
    await page.waitForTimeout(500);
    await shot(page, '06c-telegram-awaiting-confirm.png');
    await signOut(page);
    results.screenshots.push({ marker: 'signed out Youssef' });

    // ------------------------------------------------------------------ Nadia: advisor space
    console.log('- Nadia signs in');
    await login(page, 'nadia.advisor', 'Nadia2026!');
    await page.waitForURL('**/app/advisor', { timeout: 20000 });
    await page.waitForSelector('.kpi-card.total strong.kpi-value', { timeout: 25000 });
    await page.waitForSelector('li.queue-row', { timeout: 25000 });
    await page.waitForFunction(() => {
      const el = document.querySelector('.kpi-card.total strong.kpi-value');
      return el && Number(el.textContent.trim()) > 0;
    }, null, { timeout: 25000 });
    await settle(page, 900);
    await shot(page, '08-advisor-desk.png');

    // Keep the KPI snapshot for the summary file.
    const kpis = {};
    for (const key of ['total', 'pending', 'accepted', 'refused', 'processed', 'delay']) {
      const el = page.locator(`.kpi-card.${key} strong.kpi-value`).first();
      kpis[key] = (await el.innerText()).trim();
    }
    results.advisorKpis = kpis;
    console.log('  KPIs:', JSON.stringify(kpis));

    console.log('- decision modal (accept selected, reason typed, NOT submitted)');
    const pendingRow = page.locator('li.queue-row', { hasText: pendingWebReference }).first();
    await pendingRow.getByRole('button', { name: /Review & decide/ }).click();
    await page.waitForSelector('.modal.decision-modal', { timeout: 15000 });
    await page.locator('.modal .choice.accept').click();
    await page.fill('#decision-reason', 'Verified salary slips and existing savings; comfortable repayment capacity for 24 months.');
    await settle(page, 450);
    await shot(page, '09-decision-modal.png');
    await page.locator('.modal button', { hasText: 'Cancel' }).first().click();
    await page.waitForSelector('.modal.decision-modal', { state: 'detached', timeout: 10000 });

    console.log('- timeline drawer');
    await page.getByRole('tab', { name: /All/ }).click();
    await page.waitForSelector('li.queue-row', { timeout: 15000 });
    const decidedRow = page.locator('li.queue-row', { hasText: tgReference }).first();
    await decidedRow.locator('button.timeline-btn').click();
    await page.waitForSelector('aside.drawer', { timeout: 20000 });
    await page.waitForFunction(() => {
      const d = document.querySelector('aside.drawer');
      return d && d.innerText.includes('Advisor decision recorded') && d.innerText.includes('Request deposited');
    }, null, { timeout: 20000 });
    await settle(page, 800);
    await shot(page, '10-timeline-drawer.png');
    await page.locator('aside.drawer button[aria-label="Close timeline"]').click();
    await page.waitForSelector('aside.drawer', { state: 'detached', timeout: 10000 });

    console.log('- event ledger');
    await page.goto(BASE + '/app/advisor/events', { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('table tbody tr', { timeout: 25000 });
    await page.waitForFunction(() => {
      const tiles = document.querySelectorAll('.status-tile');
      return tiles.length >= 3 && /\d/.test(tiles[0].innerText);
    }, null, { timeout: 20000 });
    await settle(page, 800);
    await shot(page, '11-event-ledger.png');

    await signOut(page);
    results.screenshots.push({ marker: 'signed out Nadia' });

    // Verify nothing was mutated by the screenshot pass (read-only advisor queries).
    const stateAfter = await page.evaluate(async () => {
      const token = await fetch('http://localhost:8180/realms/lumenbank/protocol/openid-connect/token', {
        method: 'POST',
        headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
        body: 'grant_type=password&client_id=lumen-web&username=nadia.advisor&password=Nadia2026!',
      }).then((r) => r.json()).then((t) => t.access_token);
      const dash = await fetch('http://localhost:8090/api/insights/dashboard', { headers: { Authorization: `Bearer ${token}` } }).then((r) => r.json());
      return { total: dash.total, pending: dash.pending, accepted: dash.accepted, refused: dash.refused, processed: dash.processed, projection: dash.projection };
    });
    results.stateAfter = stateAfter;
    console.log('  state after pass:', JSON.stringify(stateAfter));

    await browser.close();
    results.finishedAt = new Date().toISOString();
    results.ok = consoleErrors.length === 0;
    results.imagesWritten = results.screenshots.filter((s) => s.file).length;
    fs.writeFileSync(path.join(EVIDENCE, 'screenshots-result.json'), JSON.stringify(results, null, 2));
    console.log(`\nSCREENSHOTS COMPLETE - ${results.imagesWritten} images, ${consoleErrors.length} console/network errors`);
    if (consoleErrors.length) console.log(consoleErrors.join('\n'));
    process.exit(consoleErrors.length ? 2 : 0);
  } catch (e) {
    console.error('\nERROR:', e.message, '\nURL:', page.url());
    try { await page.screenshot({ path: path.join(os.tmpdir(), 'lumen-screenshots-failure.png') }); } catch {}
    if (consoleErrors.length) console.error('Browser errors:\n' + consoleErrors.join('\n'));
    results.error = e.message;
    fs.writeFileSync(path.join(EVIDENCE, 'screenshots-result.json'), JSON.stringify(results, null, 2));
    await browser.close();
    process.exit(1);
  }
})();

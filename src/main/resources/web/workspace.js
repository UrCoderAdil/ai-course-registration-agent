import { icon } from "./icons.js";
import * as view from "./views.js";

const root = document.querySelector("#workspace");
const dialog = document.querySelector("#overlay");
const toastStack = document.querySelector("#toast");
const tokenKey = "meridian.session";
const defaultFilters = () => ({ q: "", department: "", day: "", offset: 0 });
const emptyMatch = () => ({ title: "", description: "", pending: false, error: "", shown: "" });
const state = {
  token: "", actor: null, profiles: [], account: null, page: "overview", term: "DEMO", target: "", department: "CS",
  terms: [], items: new Map(), plan: [], data: {}, menu: false, pending: false, error: "",
  allOrNone: false, planCheck: null, loginError: "", filters: defaultFilters(), chat: [], chatPending: false,
  auditOffset: 0, reviewFilter: "OPEN", ruleChoice: "", notificationsSeen: false, match: emptyMatch()
};
let requestVersion = 0;
let modalVersion = 0;
let activeModal = null;
let dialogTrigger = null;

const h = view.escape;
const byId = id => state.items.get(id) || state.plan.find(item => item.offering.id === id);
const role = () => state.actor?.role;
const own = () => role() === "STUDENT";
const target = () => own() ? undefined : state.target || undefined;
const selected = () => ({ term: state.term, student: target(), offerings: state.plan.map(item => item.offering.id), allOrNone: state.allOrNone });

class ApiError extends Error {
  constructor(response, detail) {
    super(detail.message || "The request could not be completed.");
    this.http = response.status;
    this.diagnostics = detail.diagnostics || [];
  }
}

async function api(path, { query = {}, body, token = state.token } = {}) {
  const url = new URL(path, window.location.origin);
  for (const [key, value] of Object.entries(query)) if (value !== undefined && value !== "") url.searchParams.set(key, value);
  const headers = { Accept: "application/json" };
  if (token) headers.Authorization = "Bearer " + token;
  if (body) headers["Content-Type"] = "application/json";
  const response = await fetch(url, {
    method: body ? "POST" : "GET", headers, body: body ? JSON.stringify(body) : undefined,
    credentials: "same-origin", cache: "no-store"
  });
  const detail = await response.json().catch(() => ({}));
  if (!response.ok) throw new ApiError(response, detail);
  return detail;
}

function errorText(error) {
  return error instanceof ApiError ? error.message : "Meridian could not reach the registration service.";
}

function explainError(error) {
  if (error instanceof ApiError && error.diagnostics.length) {
    return error.diagnostics.map(item => "Line " + item.line + ", column " + item.column + " · " + item.message).join(" ");
  }
  return errorText(error);
}

function remember(items = []) {
  for (const item of items) {
    const existing = state.items.get(item.offering.id);
    state.items.set(item.offering.id, { ...existing, ...item, ...(existing?.tags && !item.tags ? { tags: existing.tags } : {}) });
  }
}

function rememberBatch(batch) { remember(batch.alternatives?.results); }

function planKey() { return "meridian.plan." + state.actor?.id + "." + (target() || "own") + "." + state.term; }
function readPlan() {
  try { state.plan = JSON.parse(sessionStorage.getItem(planKey()) || "[]"); }
  catch { state.plan = []; }
  if (!Array.isArray(state.plan)) state.plan = [];
  state.plan = state.plan.filter(item => item?.offering?.id && item.offering.term === state.term);
  remember(state.plan);
}
function writePlan() {
  try { sessionStorage.setItem(planKey(), JSON.stringify(state.plan)); } catch { /* Browser storage is optional. */ }
}
function readToken() {
  try { return sessionStorage.getItem(tokenKey) || ""; } catch { return ""; }
}
function saveToken(token) {
  try {
    if (token) sessionStorage.setItem(tokenKey, token);
    else sessionStorage.removeItem(tokenKey);
  } catch { /* The current workspace can continue without browser storage. */ }
}

function allowed(page) {
  if (["overview", "catalog", "assistant", "audit"].includes(page)) return true;
  if (page === "plan") return view.canPlan(state);
  if (page === "supervisor") return own();
  if (["registration", "record"].includes(page)) return role() !== "SYS_ADMIN";
  if (page === "reviews") return ["ADVISOR", "BRANCH_OFFICER", "DEPT_ADMIN"].includes(role());
  return page === "rules" && ["DEPT_ADMIN", "SYS_ADMIN"].includes(role());
}

function currentPage() {
  const page = window.location.hash.slice(1);
  return Object.hasOwn(view.pages, page) && allowed(page) ? page : "overview";
}

function setHash(page) {
  history.replaceState(null, "", "#" + page);
}

function paint({ restore } = {}) {
  const revision = state.actor ? view.shell(state, view.renderPage(state)) : view.login(state);
  root.innerHTML = revision;
  root.setAttribute("aria-busy", String(state.pending));
  if (restore) {
    const button = [...root.querySelectorAll("[data-action]")].find(item =>
      item.dataset.action === restore.action && item.dataset.id === restore.id);
    button?.focus({ preventScroll: true });
  }
}

function navigate(page) {
  if (!allowed(page)) return;
  if (dialog.open) dialog.close();
  if (state.page === page) {
    state.menu = false;
    paint();
    return;
  }
  window.location.hash = page;
}

function goToPage() {
  if (!state.actor || state.page === currentPage()) return;
  dialog.close();
  state.page = currentPage();
  state.menu = false;
  window.scrollTo(0, 0);
  void loadPage();
}

function announce(message, isError = false) {
  const entry = document.createElement("div");
  entry.className = "toast" + (isError ? " error" : "");
  entry.innerHTML = icon(isError ? "alert" : "check", "icon-sm") + "<span>" + h(message) + "</span>";
  toastStack.append(entry);
  setTimeout(() => entry.remove(), 4200);
}

async function namesFor(account, term, session) {
  const ids = [...new Set(account.registrations.map(item => item.offering))];
  const batches = [];
  for (let offset = 0; offset < ids.length; offset += 30) {
    batches.push(api("/api/offerings", { query: { ids: ids.slice(offset, offset + 30).join(","), term }, token: session }));
  }
  return (await Promise.all(batches)).flat();
}

async function loadPage({ focus = false } = {}) {
  if (!state.actor) return;
  const version = ++requestVersion;
  const page = state.page;
  const query = { term: state.term, student: target() };
  const session = state.token;
  state.data = {};
  state.error = "";
  state.pending = true;
  paint();
  try {
    if (page === "catalog") {
      const catalog = await api("/api/catalog", { query: { ...state.filters, term: query.term, limit: 9 }, token: session });
      if (version !== requestVersion) return;
      state.data.catalog = catalog;
      remember(catalog.items);
    } else if (page === "overview" && own() || page === "registration" && (own() || state.target)) {
      const accountPromise = api("/api/status", { query, token: session });
      const results = await Promise.allSettled([
        accountPromise,
        accountPromise.then(account => namesFor(account, query.term, session)),
        page === "overview" ? api("/api/recommend", { query: { ...query, limit: 5 }, token: session }) : Promise.resolve(null)
      ]);
      if (version !== requestVersion) return;
      if (results[0].status === "rejected") throw results[0].reason;
      state.account = results[0].value;
      if (results[1].status === "fulfilled") remember(results[1].value);
      if (results[2].status === "fulfilled" && results[2].value) {
        state.data.recommendations = results[2].value;
        remember(results[2].value.results);
      }
    } else if (page === "record" && (own() || state.target)) {
      const transcript = await api("/api/transcript", { query, token: session });
      if (version !== requestVersion) return;
      state.data.transcript = transcript;
    } else if (page === "supervisor") {
      const desk = await api("/api/supervisors", { token: session });
      if (version !== requestVersion) return;
      state.data.desk = desk;
    } else if (page === "reviews") {
      const reviews = await api("/api/reviews", { token: session });
      if (version !== requestVersion) return;
      state.data.reviews = reviews;
    } else if (page === "rules") {
      const policies = await api("/api/rules", { query: { department: state.department }, token: session });
      if (version !== requestVersion) return;
      state.data.rules = policies;
    } else if (page === "audit") {
      const audit = await api("/api/audit", { token: session });
      if (version !== requestVersion) return;
      state.data.audit = audit.filter(entry => entry.action !== "RECOMMEND_EVALUATION").reverse();
      const lastPage = Math.max(0, Math.ceil(state.data.audit.length / 20) - 1);
      state.auditOffset = Math.min(state.auditOffset, lastPage * 20);
    }
  } catch (error) {
    if (version !== requestVersion) return;
    if (error instanceof ApiError && error.http === 401) {
      logout("Your session expired. Sign in again to continue.");
      return;
    }
    state.error = errorText(error);
  } finally {
    if (version === requestVersion) {
      state.pending = false;
      paint();
      if (focus) root.querySelector("#main-content")?.focus({ preventScroll: true });
      updatePageControls();
    }
  }
}

function updatePageControls() {
  const catalog = state.data.catalog;
  if (state.page === "catalog" && catalog) {
    setDisabled("previous-page", catalog.offset === 0);
    setDisabled("next-page", catalog.offset + catalog.items.length >= catalog.total);
  }
  if (state.page === "audit" && state.data.audit) {
    setDisabled("past-audit", state.auditOffset === 0);
    setDisabled("next-audit", state.auditOffset + 20 >= state.data.audit.length);
  }
}

function setDisabled(action, value) {
  const button = root.querySelector('[data-action="' + action + '"]');
  if (button) button.disabled = value;
}

async function login(token) {
  const [actor, terms] = await Promise.all([
    api("/api/session", { token }),
    api("/api/terms", { token })
  ]);
  state.token = token;
  state.actor = actor;
  state.terms = terms;
  state.term = terms.find(term => term.id === "DEMO")?.id || terms[0]?.id || "DEMO";
  state.target = actor.role === "STUDENT" || actor.role === "SYS_ADMIN" ? "" : actor.department === "DATA" ? "S020" : "S001";
  state.department = actor.department === "OPS" ? "CS" : actor.department;
  state.page = currentPage();
  state.loginError = "";
  saveToken(token);
  readPlan();
  setHash(state.page);
  await loadPage({ focus: true });
}

function logout(message = "") {
  requestVersion++;
  modalVersion++;
  state.items.clear();
  Object.assign(state, {
    token: "", actor: null, account: null, plan: [], page: "overview", filters: defaultFilters(), data: {}, chat: [],
    planCheck: null, allOrNone: false, chatPending: false, menu: false, error: "", pending: false,
    loginError: message, notificationsSeen: false, auditOffset: 0, ruleChoice: "", match: emptyMatch()
  });
  saveToken("");
  setHash("overview");
  if (dialog.open) dialog.close();
  paint();
}

function openModal(title, caption, markup, { actions = "", drawer = false, type = "", id } = {}) {
  const stamp = ++modalVersion;
  if (!dialog.open) dialogTrigger = document.activeElement;
  activeModal = { type, id, stamp };
  dialog.className = drawer ? "drawer" : "";
  dialog.innerHTML = `<header class="dialog-head"><div><h2 id="dialog-title">${h(title)}</h2>
    ${caption ? `<p>${h(caption)}</p>` : ""}</div>${view.iconButton("close", "close-modal", "Close dialog", { style: "bare" })}</header>
    <div class="dialog-body">${markup}</div>${actions ? `<div class="dialog-actions">${actions}</div>` : ""}`;
  if (!dialog.open) dialog.showModal();
  dialog.scrollTop = 0;
  return stamp;
}

function isModal(stamp) { return dialog.open && activeModal?.stamp === stamp; }
function modalError(error) {
  const slot = dialog.querySelector(".form-error");
  if (slot) slot.innerHTML = view.exception(explainError(error));
  else announce(explainError(error), true);
}

function togglePlan(id, clicked) {
  const existing = state.plan.find(item => item.offering.id === id);
  const item = byId(id);
  if (!item || !view.canPlan(state)) return;
  const sameCourse = state.plan.find(planned => planned.offering.code === item.offering.code);
  if (!existing && sameCourse) {
    announce("Remove the other section of " + item.offering.code + " before adding this one.", true);
    return;
  }
  if (!existing && state.plan.length >= 20) {
    announce("A course plan can include up to 20 sections.", true);
    return;
  }
  state.plan = existing ? state.plan.filter(entry => entry.offering.id !== id) : [...state.plan, item];
  state.planCheck = null;
  writePlan();
  announce(existing ? "Removed from your plan." : item.title + " added to your plan.");
  const wasDialog = clicked?.closest("dialog");
  if (wasDialog && clicked.textContent.includes("plan")) {
    clicked.innerHTML = icon(existing ? "plus" : "check", "icon-sm") + (existing ? "Add to plan" : "In plan");
    clicked.className = clicked.className.replace(/\b(ghost|outline)\b/, existing ? "outline" : "ghost");
  }
  const scrollX = window.scrollX;
  const scrollY = window.scrollY;
  paint({ restore: wasDialog ? undefined : { action: "toggle-plan", id } });
  updatePageControls();
  window.scrollTo(scrollX, scrollY);
}

async function ask(input) {
  if (!input || state.chatPending) return;
  const session = state.token;
  const term = state.term;
  const entry = { input };
  state.chat = [...state.chat, entry].slice(-15);
  state.chatPending = true;
  paint();
  try {
    const results = await api("/api/agent/resolve", { body: { text: input, term }, token: session });
    if (state.token !== session || state.term !== term) return;
    entry.results = results;
    for (const result of results) remember(result.matches);
  } catch (error) {
    if (state.token !== session || state.term !== term) return;
    entry.error = errorText(error);
  } finally {
    if (state.token === session && state.term === term) {
      state.chatPending = false;
      if (state.page === "assistant") {
        paint();
        root.querySelector(".chat-form input")?.focus();
        root.querySelector(".chat-form")?.scrollIntoView({ block: "nearest" });
      }
    }
  }
}

async function findSupervisor(title, description) {
  if (state.match.pending) return;
  const session = state.token;
  const match = state.match = { title, description, pending: true, error: "", shown: "" };
  paint();
  try {
    const result = await api("/api/supervisors/match", { body: { title, description }, token: session });
    match.shown = result.id;
    if (state.token === session && state.data.desk) {
      state.data.desk.matches = [result, ...state.data.desk.matches.filter(item => item.id !== result.id)].slice(0, 10);
    }
  } catch (error) {
    match.error = errorText(error);
  } finally {
    match.pending = false;
    if (state.token === session) {
      if (state.page === "supervisor" && !state.pending) {
        paint();
        if (match.shown) revealMatch();
      } else announce(match.error || "Your supervisor match is ready.", Boolean(match.error));
    }
  }
}

function revealMatch() {
  const result = root.querySelector("#match-result");
  result?.focus({ preventScroll: true });
  result?.scrollIntoView({ block: "start" });
}

function keepDraft(event) {
  if (event.target.form?.dataset.form === "supervisor") state.match[event.target.name] = event.target.value;
}

async function checkPlan(button) {
  button.disabled = true;
  const version = requestVersion;
  try {
    const result = await api("/api/check", { body: selected() });
    if (version !== requestVersion) return;
    state.planCheck = result;
    rememberBatch(result);
    paint();
    root.querySelector(".stack > section:last-child")?.scrollIntoView({ block: "nearest" });
  } catch (error) {
    if (version === requestVersion) announce(errorText(error), true);
  } finally { button.disabled = false; }
}

function confirmationActions(text, action, extra = "primary") {
  return `<div class="form-error" role="alert"></div><div class="action-row">
    ${view.button("Cancel", "close-modal")}${view.button(text, action, { style: extra })}</div>`;
}

async function previewPlan(trigger) {
  const stamp = openModal("Review submission", "The registration engine checks every selected offering.", view.busy("Checking your selections"));
  try {
    const preview = await api("/api/registration/preview", { body: selected() });
    if (!isModal(stamp)) return;
    openModal("Review submission", "Registering for " + preview.student + " · " + preview.request.term,
      `<div class="help-block"><strong>${preview.request.allOrNone ? "All-or-none submission" : "Individual course decisions"}</strong>
      <p>Review these results before submitting. Seat availability is checked again when you confirm.</p></div>
      ${preview.decisions.map(item => view.decision(state, item)).join("")}`,
      { type: "confirm-plan", id: preview.confirmationToken, actions: confirmationActions("Confirm registration", "confirm-plan") });
  } catch (error) {
    if (isModal(stamp)) openModal("Review submission", "", view.exception(errorText(error)));
  } finally { trigger.disabled = false; }
}

async function confirmPlan(trigger) {
  const stamp = activeModal?.stamp;
  const token = activeModal?.id;
  const actor = state.token;
  trigger.disabled = true;
  try {
    const result = await api("/api/registration/confirm", { body: { confirmationToken: token, confirmed: true } });
    if (state.token !== actor) return;
    rememberBatch(result);
    const applied = new Set(result.decisions.filter(item => ["APPROVED", "WAITLISTED", "PENDING_MANUAL_REVIEW"].includes(item.status) &&
      item.registrationId).map(item => item.offeringId));
    state.plan = state.plan.filter(item => !applied.has(item.offering.id));
    state.planCheck = null;
    state.notificationsSeen = false;
    writePlan();
    paint();
    if (!isModal(stamp)) {
      announce("Registration results are available.");
      return;
    }
    openModal("Registration results", "The latest decision for each submitted section.",
      view.batch(state, result), { actions: view.button("View my registrations", "goto", { id: "registration", style: "primary" }) });
  } catch (error) {
    if (isModal(stamp)) modalError(error);
    else announce(errorText(error), true);
  } finally { trigger.disabled = false; }
}

async function previewWithdrawal(id) {
  const stamp = openModal("Review withdrawal", "", view.busy("Checking registration status"));
  try {
    const preview = await api("/api/withdrawal/preview", { body: { registration: id } });
    if (!isModal(stamp)) return;
    openModal("Withdraw from this section?", "An approved seat will be released to the next eligible student.",
      preview.decisions.map(item => view.decision(state, item)).join(""),
      { type: "confirm-withdraw", id: preview.confirmationToken, actions: confirmationActions("Confirm withdrawal", "confirm-withdraw", "danger") });
  } catch (error) {
    if (isModal(stamp)) openModal("Withdrawal unavailable", "", view.exception(errorText(error)));
  }
}

async function confirmWithdrawal(trigger) {
  const stamp = activeModal?.stamp;
  trigger.disabled = true;
  try {
    const result = await api("/api/withdrawal/confirm", { body: { confirmationToken: activeModal?.id, confirmed: true } });
    if (!isModal(stamp)) return;
    dialog.close();
    state.notificationsSeen = false;
    announce(result.promotions ? "Withdrawn. A waitlisted student was promoted." : "Registration withdrawn.");
    await loadPage();
  } catch (error) {
    if (isModal(stamp)) modalError(error);
  } finally { trigger.disabled = false; }
}

async function explain(id, audit) {
  const stamp = openModal("Decision details", "", view.busy("Loading the decision"), { drawer: true });
  try {
    const result = await api("/api/explain", { query: audit ? { decision: id } : { registration: id } });
    if (isModal(stamp)) openModal("Decision details", "Recorded reasons and next steps", view.decision(state, result), { drawer: true });
  } catch (error) {
    if (isModal(stamp)) openModal("Decision unavailable", "", view.exception(errorText(error)), { drawer: true });
  }
}

function openCourse(id) {
  const item = byId(id);
  if (item) openModal(item.title, item.offering.id, view.courseDetail(state, item), { drawer: true, type: "course", id });
}

function openSearch(initial = "") {
  openModal("Find a course", "Search the selected term, or jump to the full catalog.",
    `<form class="inline-form" data-form="quick-search"><label class="search-box">${icon("search")}
      <input name="q" aria-label="Course search" placeholder="Course title or code…" value="${h(initial)}"></label>
      <button type="submit" class="button primary">Search catalog</button></form>`);
  dialog.querySelector("input")?.focus();
}
async function notifications() {
  if (role() === "SYS_ADMIN" || !own() && !state.target) {
    openModal("Notifications", "", view.empty("No student notifications", "Select a student to view registration activity.",
      { iconName: "bell", compact: true }), { drawer: true });
    return;
  }
  const stamp = openModal("Notifications", "Registration updates for " + (own() ? "your account" : state.target),
    view.busy("Loading recent updates"), { drawer: true });
  try {
    const account = await api("/api/status", { query: { term: state.term, student: target() } });
    if (!isModal(stamp)) return;
    state.account = account;
    state.notificationsSeen = true;
    paint();
    const notices = account.notifications;
    openModal("Notifications", "Registration updates for this term", notices.length ? `<ul class="list">${notices.map(item =>
      `<li class="list-row">${view.tile("bell")}<div class="list-text"><strong>${h(item.message)}</strong>
      <span class="meta">${h(view.moment(item.timestamp))}</span></div>${view.status(item.status)}</li>`).join("")}</ul>`
      : view.empty("You’re all caught up", "Changes to your registrations will appear here.", { iconName: "bell", compact: true }), { drawer: true });
  } catch (error) {
    if (isModal(stamp)) openModal("Notifications", "", view.exception(errorText(error)), { drawer: true });
  }
}
function accountMenu() {
  openModal("Workspace account", state.actor.id + " · " + view.label(role()), `
    <div class="help-block"><strong>${h(state.actor.department)}</strong><p>Department access for the current session.</p></div>
    <div class="action-row">${view.button(state.profiles.length ? "Switch account" : "Sign out", "logout", { iconName: "logout", style: "primary" })}</div>`);
}
function help() {
  const steps = view.canPlan(state) ? [
    ["Find a section", "Search the catalog or ask Meridian for course names and codes."],
    ["Check your plan", "Add sections, then review eligibility and decide whether to submit all or none."],
    ["Confirm and track", "Confirm your registration and follow any review or waitlist updates."]
  ] : [
    ["Find an offering", "Search the catalog by course title or code."],
    ["Use your access scope", "Use the workspace navigation to find the records and actions available to your role."]
  ];
  openModal("Registration help", "", steps.map(([name, description]) =>
    `<div class="help-block"><strong>${name}</strong><p>${description}</p></div>`).join(""));
}

function reviewEntry(id, kind) {
  const task = kind === "review-task" ? state.data.reviews?.find(item => item.id === id) : null;
  const item = task ? task.evidence : state.account?.registrations.find(row => row.id === id)?.decision;
  if (!item) return;
  const title = task ? "Review registration" : kind === "request-review" ? "Request a registration review" : "Approve an exception";
  const resolved = task && task.status !== "OPEN";
  openModal(title, task ? task.student + " · " + view.label(task.status) : item.course,
    view.decision(state, item) + (task?.justification ? `<div class="help-block"><strong>Student justification</strong><p>${h(task.justification)}</p></div>` : "")
      + (resolved ? "" : `<form class="form-grid" data-form="${kind}" data-id="${h(id)}">
        <label class="form-field">Written justification<textarea class="input" name="justification" maxlength="1000" required></textarea></label>
        <div class="form-message"></div><div class="action-row">
           ${task ? '<button class="button danger" name="outcome" value="decline" type="submit">Decline request</button>' : ""}
           <button class="button primary" name="outcome" value="approve" type="submit">${kind === "request-review" ? "Send review request" : "Approve registration"}</button>
        </div></form>`), { drawer: true });
}

function pager(delta) {
  const page = state.data.catalog;
  const offset = page?.offset + delta * page?.limit;
  if (!page || offset < 0 || offset >= page.total) return;
  state.filters.offset = offset;
  void loadPage({ focus: true });
}

function auditPage(delta) {
  if (!state.data.audit) return;
  const offset = state.auditOffset + delta * 20;
  if (offset < 0 || offset >= state.data.audit.length) return;
  state.auditOffset = offset;
  paint();
  updatePageControls();
}

const actions = {
  goto: id => navigate(id),
  menu: () => { state.menu = !state.menu; paint(); },
  "quick-search": () => openSearch(),
  "close-modal": () => dialog.close(),
  "toggle-plan": togglePlan,
  "course-detail": openCourse,
  "clear-filters": () => { state.filters = defaultFilters(); void loadPage(); },
  "previous-page": () => pager(-1),
  "next-page": () => pager(1),
  "check-plan": (_, button) => checkPlan(button),
  "preview-plan": (_, button) => previewPlan(button),
  "confirm-plan": (_, button) => confirmPlan(button),
  "preview-withdraw": previewWithdrawal,
  "confirm-withdraw": (_, button) => confirmWithdrawal(button),
  "decision-detail": id => explain(id, false),
  "audit-decision": id => explain(id, true),
  "assistant-example": id => ask(id),
  "show-match": id => { state.match.shown = id; paint(); revealMatch(); },
  "review-task": id => reviewEntry(id, "review-task"),
  "request-review": id => reviewEntry(id, "request-review"),
  "direct-override": id => reviewEntry(id, "direct-override"),
  "past-audit": () => auditPage(-1),
  "next-audit": () => auditPage(1),
  notifications, help,
  account: accountMenu,
  logout: () => logout(),
  reload: () => loadPage()
};

function handleClick(event) {
  const button = event.target.closest("[data-action]");
  if (!button || button.disabled) return;
  const name = button.dataset.action;
  if (Object.hasOwn(actions, name)) actions[name](button.dataset.id, button);
}

const changes = {
  term: value => {
    state.term = value;
    state.account = null;
    state.filters.offset = 0;
    state.planCheck = null;
    state.chat = [];
    state.chatPending = false;
    state.notificationsSeen = false;
    readPlan();
    void loadPage();
  },
  "all-or-none": (_, input) => { state.allOrNone = input.checked; state.planCheck = null; paint(); },
  "review-filter": value => { state.reviewFilter = value; paint(); },
  "rule-version": value => { state.ruleChoice = value; paint(); }
};

async function submitForm(event) {
  const form = event.target.closest("[data-form]");
  if (!form) return;
  event.preventDefault();
  const name = form.dataset.form;
  const data = Object.fromEntries(new FormData(form));
  const buttons = [...form.querySelectorAll('button[type="submit"]')];
  const stamp = dialog.open ? activeModal?.stamp : null;
  const slot = form.querySelector(".form-message");
  if (slot) slot.innerHTML = "";
  buttons.forEach(button => { button.disabled = true; });
  try {
    switch (name) {
      case "demo-login": {
        const result = await api("/demo/session", { body: { profile: data.profile }, token: "" });
        await login(result.token);
        break;
      }
      case "token-login":
        await login(data.token.trim());
        break;
      case "quick-search":
        state.filters = { ...defaultFilters(), q: data.q.trim() };
        if (state.page === "catalog") {
          dialog.close();
          await loadPage({ focus: true });
        } else navigate("catalog");
        break;
      case "catalog":
        state.filters = { ...data, q: data.q.trim(), offset: 0 };
        await loadPage({ focus: true });
        break;
      case "target":
        state.target = data.student.trim().toUpperCase();
        state.account = null;
        state.planCheck = null;
        readPlan();
        await loadPage();
        break;
      case "assistant":
        await ask(data.text.trim());
        break;
      case "supervisor":
        await findSupervisor(data.title.trim(), data.description.trim());
        break;
      case "department":
        state.department = data.department.trim().toUpperCase();
        state.ruleChoice = "";
        await loadPage();
        break;
      case "rules": {
        const result = await api("/api/rules", { body: { department: state.department, source: data.source } });
        announce("Activated " + result.version + ".");
        state.ruleChoice = result.version;
        await loadPage();
        break;
      }
      case "capacity": {
        const result = await api("/api/capacity", { body: { offering: data.offering.trim().toUpperCase(), capacity: Number(data.capacity) } });
        if (slot) slot.innerHTML = view.notice("Capacity updated to " + result.offering.capacity + (result.promotions ? " · " + result.promotions + " promoted." : "."));
        break;
      }
      case "review-task": {
        const approve = event.submitter?.value === "approve";
        await api("/api/reviews/resolve", { body: { review: form.dataset.id, approve, justification: data.justification.trim() } });
        if (isModal(stamp)) dialog.close();
        announce(approve ? "Registration approved." : "Request declined.");
        await loadPage();
        break;
      }
      case "request-review":
        await api("/api/overrides", { body: { registration: form.dataset.id, justification: data.justification.trim() } });
        if (isModal(stamp)) dialog.close();
        announce("Registration review requested.");
        break;
      case "direct-override":
        await api("/api/overrides/approve", { body: { registration: form.dataset.id, justification: data.justification.trim() } });
        if (isModal(stamp)) dialog.close();
        announce("Exception approved.");
        await loadPage();
        break;
    }
  } catch (error) {
    if (name.endsWith("-login")) {
      state.loginError = errorText(error);
      const loginError = root.querySelector(".login-error");
      if (loginError) loginError.innerHTML = view.exception(state.loginError);
    } else if (slot) slot.innerHTML = view.exception(explainError(error));
    else announce(explainError(error), true);
  } finally {
    for (const button of buttons) button.disabled = false;
  }
}

document.addEventListener("click", handleClick);
document.addEventListener("submit", submitForm);
document.addEventListener("input", keepDraft);
document.addEventListener("change", event => {
  const name = event.target.dataset.change;
  if (Object.hasOwn(changes, name)) changes[name](event.target.value, event.target);
});
document.addEventListener("keydown", event => {
  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === "k" && state.actor) {
    event.preventDefault();
    openSearch();
  } else if (event.key === "Escape" && state.menu) {
    state.menu = false;
    paint();
  }
});
window.addEventListener("hashchange", goToPage);
dialog.addEventListener("close", () => {
  if (dialog.open) return;
  activeModal = null;
  const trigger = dialogTrigger;
  if (trigger?.isConnected) trigger.focus({ preventScroll: true });
  dialogTrigger = null;
});

async function start() {
  try {
    const config = await api("/app-config", { token: "" });
    state.profiles = config.profiles;
    const token = readToken();
    if (token) {
      await login(token);
      return;
    }
  } catch (error) {
    saveToken("");
    state.loginError = errorText(error);
  }
  paint();
}

void start();

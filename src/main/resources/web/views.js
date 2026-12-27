import { icon } from "./icons.js";

export const labels = {
  STUDENT: "Graduate student", ADVISOR: "Faculty advisor", BRANCH_OFFICER: "Branch officer",
  DEPT_ADMIN: "Department admin", SYS_ADMIN: "System admin",
  APPROVED: "Approved", REJECTED: "Rejected", WAITLISTED: "Waitlisted",
  PENDING_MANUAL_REVIEW: "In review", WITHDRAWN: "Withdrawn",
  OPEN: "Open", DECLINED: "Declined", CANCELLED: "Cancelled"
};
export const pages = {
  overview: ["Overview", "grid"], catalog: ["Course catalog", "book"], assistant: ["Meridian assistant", "spark"],
  registration: ["My registration", "calendar"], record: ["Academic record", "files"], supervisor: ["Thesis supervisor", "cap"], plan: ["Course plan", "bookmark"],
  reviews: ["Review queue", "task"], rules: ["Policies & capacity", "settings"], audit: ["Audit history", "shield"]
};
const statusTones = {
  APPROVED: "green", OPEN: "blue", PENDING_MANUAL_REVIEW: "blue", WAITLISTED: "amber",
  REJECTED: "red", DECLINED: "red", WITHDRAWN: "", CANCELLED: ""
};
const topics = { ai: "AI", data: "Data", systems: "Systems", research: "Research" };
const facultyDays = { MON: "Mon", TUE: "Tue", WED: "Wed", THU: "Thu", FRI: "Fri", SAT: "Sat", SUN: "Sun" };
const dayOrder = Object.keys(facultyDays);
const COMPONENTS = {
  prereq_readiness: "Prerequisite readiness", degree_relevance: "Degree relevance", interest_match: "Interest match",
  performance_fit: "Performance fit", schedule_load: "Schedule fit", availability: "Seat availability"
};

export const escape = value => String(value ?? "").replace(/[&<>"']/g, char => ({
  "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;"
}[char]));
const h = escape;
const cap = value => value.charAt(0).toUpperCase() + value.slice(1).toLowerCase();
const dt = (value, options) => value ? new Intl.DateTimeFormat(undefined, options).format(new Date(value)) : "—";
export const date = value => dt(value, { month: "short", day: "numeric", year: "numeric" });
export const moment = value => dt(value, { month: "short", day: "numeric", hour: "numeric", minute: "2-digit" });
export const label = value => labels[value] || String(value || "Unknown").replaceAll("_", " ").toLowerCase().replace(/^./, first => first.toUpperCase());
export const percent = value => Math.round(value * 100) + "%";
export const timer = minutes => {
  const hrs = Math.floor(minutes / 60);
  return (hrs % 12 || 12) + ":" + String(minutes % 60).padStart(2, "0") + (hrs < 12 ? " AM" : " PM");
};
export const schedule = offering => offering?.slot ? offering.slot.days.slice()
  .sort((a, b) => dayOrder.indexOf(a) - dayOrder.indexOf(b)).map(day => facultyDays[day] || day).join(", ")
    + " · " + timer(offering.slot.start) + "–" + timer(offering.slot.end) : "Schedule unavailable";

export function button(text, action, { iconName, style = "outline", id, small = false, disabled = false } = {}) {
  return `<button type="button" class="button ${style}${small ? " sm" : ""}" data-action="${h(action)}"${id ? ` data-id="${h(id)}"` : ""}
    ${disabled ? " disabled" : ""}>${iconName ? icon(iconName, "icon-sm") : ""}${h(text)}</button>`;
}
export function iconButton(name, action, title, { id, style = "", notification = false } = {}) {
  return `<button type="button" class="icon-button ${style}" aria-label="${h(title)}" title="${h(title)}" data-action="${h(action)}"
    ${id ? ` data-id="${h(id)}"` : ""}>${icon(name)}${notification ? '<span class="notification-indicator"></span>' : ""}</button>`;
}
export function textButton(text, action, id) {
  return `<button type="button" class="text-button" data-action="${h(action)}"${id ? ` data-id="${h(id)}"` : ""}>${h(text)}</button>`;
}
export function option(id, text, selected = "") {
  return `<option value="${h(id)}"${id === selected ? " selected" : ""}>${h(text)}</option>`;
}
export function select(name, title, options, { iconName, className = "", action } = {}) {
  return `<label class="select-wrap ${className}">${iconName ? icon(iconName, "select-leading") : ""}
    <select name="${h(name)}" aria-label="${h(title)}" ${action ? `data-change="${h(action)}"` : ""}>${options.join("")}</select>${icon("down", "icon-sm")}</label>`;
}
export function pill(text, tone = "", dot = false) {
  return `<span class="pill ${tone}">${dot ? '<span class="pill-dot"></span>' : ""}${h(text)}</span>`;
}
export const status = value => pill(label(value), statusTones[value] || "", true);
export const tile = (name, tone = "", size = "") => `<span class="icon-tile ${tone} ${size}">${icon(name)}</span>`;
export const toneOf = item => (item?.tags || []).find(tag => Object.hasOwn(topics, tag)) || "";
export const titleOf = (s, item) => s.items.get(item.offering)?.title || item.decision?.course || item.offering;
export function courseMark(item = {}) {
  const tone = toneOf(item);
  return `<span class="course-monogram ${tone}">${icon({ ai: "spark", data: "layers", systems: "grid", research: "files" }[tone] || "book")}</span>`;
}
export const brand = () => `<a class="brand" href="#overview"><img src="/assets/meridian.svg" width="42" height="42" alt="">
  <div><strong>Meridian</strong><span>Academic workspace</span></div></a>`;
export const busy = label => `<div class="placeholder card" role="status"><span>${h(label)}</span></div>`;
export function empty(title, copy, { iconName = "inbox", compact = false, action = "" } = {}) {
  return `<div class="empty${compact ? " compact" : ""}">${tile(iconName, "", "lg")}<h3>${h(title)}</h3>
    ${copy ? `<p>${h(copy)}</p>` : ""}${action ? `<div class="action-row">${action}</div>` : ""}</div>`;
}
export const exception = message => `<div class="inline-warning" role="alert">${h(message)}</div>`;
export const notice = message => `<div class="inline-success" role="status">${h(message)}</div>`;
export function section(title, subtitle, action = "", iconName = "") {
  return `<header class="section-header"><div><div class="section-title">${iconName ? icon(iconName) : ""}<h2>${h(title)}</h2></div>
    ${subtitle ? `<p>${h(subtitle)}</p>` : ""}</div>${action}</header>`;
}
function intro(title, copy, actions = "") {
  return `<header class="page-intro"><div><h1>${h(title)}</h1><p class="subtitle">${h(copy)}</p></div>${actions ? `<div class="page-actions">${actions}</div>` : ""}</header>`;
}
export function termSelect(s) {
  if (s.terms.length < 1) return "";
  return select("term", "Academic term", s.terms.map(term => option(term.id, term.name, s.term)), { iconName: "calendar", action: "term", className: "term" });
}
export const canPlan = s => s.actor?.role === "STUDENT" || s.actor?.role === "BRANCH_OFFICER";
export const isStudent = s => s.actor?.role === "STUDENT";
export function shell(s, pageContent) {
  const [title] = pages[s.page];
  const role = s.actor.role;
  const planCount = s.plan.length;
  const nav = list => list.map(key => {
    const [pageTitle, name] = pages[key];
    const text = !isStudent(s) && key === "registration" ? "Student registrations" : pageTitle;
    return `<a class="nav-link" href="#${key}"${s.page === key ? ' aria-current="page"' : ""}>${icon(name)}${text}
      ${key === "plan" && planCount ? `<span class="nav-label-count">${planCount}</span>` : ""}</a>`;
  }).join("");
  const management = [];
  if (["ADVISOR", "BRANCH_OFFICER", "DEPT_ADMIN"].includes(role)) management.push("reviews");
  if (["DEPT_ADMIN", "SYS_ADMIN"].includes(role)) management.push("rules");
  const unread = s.account?.notifications?.length > 0 && !s.notificationsSeen;
  const user = isStudent(s) ? "Student " + s.actor.id : label(role);
  return `<div class="layout${s.menu ? " menu-open" : ""}">
    <button class="scrim" type="button" data-action="menu" aria-label="Close navigation"></button>
    <aside class="sidebar">${brand()}
      <div class="nav-scroll">
        <nav class="nav-group" aria-label="Workspace"><p class="eyebrow nav-label">Workspace</p>${nav(["overview", "catalog", "assistant"])}</nav>
        ${role !== "SYS_ADMIN" ? `<nav class="nav-group" aria-label="Registration"><p class="eyebrow nav-label">Registration</p>
          ${nav([...(canPlan(s) ? ["plan"] : []), "registration", "record", ...(isStudent(s) ? ["supervisor"] : [])])}</nav>` : ""}
        <nav class="nav-group" aria-label="Administration"><p class="eyebrow nav-label">${isStudent(s) ? "Account" : "Administration"}</p>
          ${nav([...management, "audit"])}</nav>
      </div>
      <div class="sidebar-foot"><div class="help-card">${icon("help")}<div><strong>Registration help</strong><button type="button" data-action="help">Open quick guide</button></div></div>
        <button type="button" class="account-button" data-action="account" aria-label="Account menu">
          <span class="avatar">${h(s.actor.id.slice(0, 1) + s.actor.id.slice(-2))}</span>
          <span class="account-copy"><strong>${h(user)}</strong><small>${h(isStudent(s) ? "Graduate student" : s.actor.department + " · " + s.actor.id)}</small></span>${icon("more")}
        </button>
      </div>
    </aside>
    <div class="workarea">
      <div class="topbar">
        <div class="breadcrumb">${iconButton("menu", "menu", "Open navigation", { style: "bare mobile-menu" })}
          <span>Workspace</span><span>${icon("chevron", "icon-sm")}</span><strong>${h(title)}</strong></div>
        <div class="top-actions">
          <button type="button" class="search-launch" data-action="quick-search" aria-label="Quick search">
            ${icon("search", "icon-sm")}<span>Find a course</span><kbd>Ctrl K</kbd>
          </button>
          <span class="top-divider"></span>
          ${iconButton("bell", "notifications", "Notifications", { notification: unread })}
        </div>
      </div>
      <main id="main-content" tabindex="-1">${pageContent}</main>
    </div>
  </div>`;
}
export function login(s) {
  const quick = s.profiles.length ? `<form class="login-form card form-grid" data-form="demo-login">
      <label class="form-field">Demo profile${select("profile", "Demo profile", s.profiles.map(profile =>
        option(profile.id, profile.name + " · " + profile.id, "S001")))}</label>
      <button type="submit" class="button primary">${icon("check", "icon-sm")} Continue with demo profile</button>
    </form>` : "";
  const tokenForm = `<form class="form-grid" data-form="token-login"><label class="form-field">Access token
    <input class="input" type="password" name="token" autocomplete="off" spellcheck="false" placeholder="Paste your access token" required></label>
    <button type="submit" class="button primary">Sign in with token</button></form>`;
  return `<div class="login"><div class="login-side"><div><h1>Plan a semester that fits.</h1>
     <p>Discover graduate courses, check eligibility, and manage registration in one workspace.</p></div></div>
    <main class="login-main" id="main-content">${brand()}<h2>Welcome to Meridian</h2>
      <p>${s.profiles.length ? "Choose a synthetic account to explore the registration workspace." : "Sign in with a registration access token."}</p>
      ${quick}<div class="login-form card">${s.profiles.length ? `<details><summary>Use an access token</summary>${tokenForm}</details>` : tokenForm}</div>
      <div class="login-error" role="status">${s.loginError ? exception(s.loginError) : ""}</div>
    </main></div>`;
}
function availability(offering) {
  const free = offering.capacity - offering.enrolled;
  return free === 0 ? pill(offering.waitlist ? "Waitlist" : "Full", "amber", true)
    : free <= 3 ? pill(free + " seat" + (free === 1 ? "" : "s") + " left", "amber", true) : pill(free + " seats open", "green", true);
}
function addButton(s, item, small = false) {
  if (!canPlan(s)) return "";
  const id = item.offering.id;
  const added = s.plan.some(plan => plan.offering.id === id);
  return button(added ? "In plan" : "Add to plan", "toggle-plan", { id, iconName: added ? "check" : "plus", small, style: added ? "ghost" : "outline" });
}
export function courseRow(s, item, { withScore = false, withPlan = true } = {}) {
  const offering = item.offering;
  return `<li class="list-row${withScore ? " recommendation-row" : ""}">${courseMark(s.items.get(offering.id) || item)}<div class="list-text">
      <strong>${textButton(item.title, "course-detail", offering.id)}</strong>
      <span class="meta">${h(offering.code)} · ${item.credits} credits · ${h(offering.slot.days.map(day => facultyDays[day] || day).join(", "))}</span>
    </div>${withScore && item.compatibility ? pill(percent(item.compatibility.score) + " match", "green") : ""}
    ${withPlan ? addButton(s, item, true) : ""}</li>`;
}
function courseCard(s, item) {
  const offering = item.offering;
  return `<article class="course-card card">
    <div class="course-card-top">${courseMark(item)}${availability(offering)}</div>
    <div><p class="meta">${h(offering.code)} · Section ${h(offering.section)}</p>
      <h3><button type="button" data-action="course-detail" data-id="${h(offering.id)}">${h(item.title)}</button></h3></div>
    <div class="course-line"><span>${icon("layers", "icon-sm")}${item.credits} credits</span>
      <span>${icon("calendar", "icon-sm")}${h(schedule(offering))}</span></div>
    <div class="action-row">${pill(item.department || "Elective")}${addButton(s, item)}</div>
  </article>`;
}
export function courseDetail(s, item) {
  const offering = item.offering;
  return `<div class="split-actions"><div class="action-row">${courseMark(item)}${pill(offering.code)}${availability(offering)}</div>${addButton(s, item)}</div>
    <p class="course-description">${h(item.description || item.degreeProgress || "Graduate course offering.")}</p>
    <div class="help-block"><strong>Class meeting</strong><p>${h(schedule(offering))} · Section ${h(offering.section)} · ${item.credits} credits</p></div>
    ${item.compatibility ? scoreCard(item.compatibility) : ""}`;
}
function scoreCard(score) {
  return `<div class="help-block"><div class="split-actions"><strong>Compatibility breakdown</strong>${pill(percent(score.score) + " · " + label(score.band), "green")}</div>
    <p>${h(score.explanation)}${score.confidence !== undefined ? " · " + percent(score.confidence) + " data confidence" : ""}</p>
    <div class="score-detail">${Object.entries(score.components).map(([key, item]) =>
      `<div class="score-line"><span>${h(COMPONENTS[key] || key)}</span><progress value="${item.value}" max="1" aria-label="${h(COMPONENTS[key] || key)}"></progress>
        <span>${percent(item.value)} · ${percent(item.weight)} weight</span></div>`).join("")}</div></div>`;
}
const sentence = count => count === 1 ? "course" : "courses";
export function overview(s) {
  if (!isStudent(s)) return staffOverview(s);
  const account = s.account;
  const term = s.terms.find(candidate => candidate.id === s.term);
  const window = account?.registrationWindow;
  const isOpen = window && Date.now() >= Date.parse(window.opens) && Date.now() <= Date.parse(window.closes);
  const hasClosed = window && Date.now() > Date.parse(window.closes);
  const registrations = account?.registrations || [];
  const approved = registrations.filter(item => item.decision.status === "APPROVED");
  const waiting = registrations.filter(item => item.decision.status === "WAITLISTED");
  const pending = registrations.filter(item => item.decision.status === "PENDING_MANUAL_REVIEW");
  const current = registrations.filter(item => ["APPROVED", "WAITLISTED", "PENDING_MANUAL_REVIEW"].includes(item.decision.status));
  const recs = s.data.recommendations?.results || [];
  const metrics = [
    ["layers", "", "Enrolled credits", account?.credits ?? "—", approved.length + " approved " + sentence(approved.length)],
    ["bookmark", "blue", "Courses in plan", s.plan.length, "Ready for an eligibility check"],
    ["task", "violet", "In review", pending.length, "Awaiting a decision"],
    ["clock", "amber", "Waitlisted", waiting.length, "Queued for an open seat"]
  ];
  return intro("Registration overview", "Plan your semester and keep track of your enrollment.", termSelect(s)) + `
    <section class="hero" aria-label="Plan your semester"><div class="hero-content">
      ${pill(isOpen ? "Registration open" : hasClosed ? "Registration closed" : "Registration window", "", true)}
      <h2>Build your next semester.</h2>
      <p>Explore graduate courses, check your eligibility, and build a schedule that fits.</p>
      <div class="action-row">${button("Explore courses", "goto", { id: "catalog", style: "light" })}
        ${button("Ask Meridian", "goto", { id: "assistant", iconName: "spark", style: "dark-outline" })}</div></div>
      ${window ? `<span class="hero-note">${icon("calendar", "icon-sm")}${isOpen ? "Closes " : hasClosed ? "Closed " : "Opens "}${h(date(isOpen || hasClosed ? window.closes : window.opens))}</span>` : ""}
    </section>
    <section class="metric-grid" aria-label="Registration summary">${metrics.map(([name, tone, title, value, note]) => `<article class="card metric">
      <div class="metric-top">${tile(name, tone)}${title}</div><strong>${value}</strong><span class="meta">${note}</span></article>`).join("")}</section>
    <div class="layout-pair"><section class="card">${section("Recommended for you", "Eligible electives ranked by fit.", textButton("View catalog", "goto", "catalog"), "spark")}
      ${recs.length ? `<ul class="list">${recs.slice(0, 3).map(item => courseRow(s, item, { withScore: true })).join("")}</ul>`
        : empty("No eligible electives to show", s.data.recommendations?.message || "Recommendations will appear here when available.", { compact: true })}
    </section>
    <div class="stack"><section class="card">${section("My registration", "Approved courses and active requests.", textButton("View all", "goto", "registration"), "calendar")}
      ${current.length ? `<ul class="list">${current.slice(0, 4).map(item =>
        `<li class="list-row">${tile("book")}<div class="list-text"><strong>${h(titleOf(s, item))}</strong><span class="meta">${h(item.decision.course)} · Section ${h(item.offering.split("-").at(-1))}</span></div>${status(item.decision.status)}</li>`).join("")}</ul>`
        : empty("No registrations yet", "Submit your course plan when you are ready.", { compact: true })}
    </section>${window || term?.addDropDeadline ? `<section class="card">${section("Key dates", "")}<ul class="list">
      ${window ? `<li class="list-row">${tile("clock", "blue")}<div class="list-text"><strong>Registration closes</strong></div>${pill(date(window.closes))}</li>` : ""}
      ${term?.addDropDeadline ? `<li class="list-row">${tile("flag", "violet")}<div class="list-text"><strong>Add/drop deadline</strong></div>${pill(date(term.addDropDeadline))}</li>` : ""}
      </ul></section>` : ""}</div></div>`;
}
function staffOverview(s) {
  const role = label(s.actor.role);
  const tiles = [
    ["catalog", "book", "Course catalog", "Search sections and see current seat availability."],
    ...(s.actor.role === "SYS_ADMIN" ? [] : [["registration", "calendar", "Student registrations", "Look up a student and review their registration decisions."]]),
    ...(["ADVISOR", "BRANCH_OFFICER", "DEPT_ADMIN"].includes(s.actor.role) ? [["reviews", "task", "Review queue", "Review consent and exception requests in your scope."]] : []),
    ...(["DEPT_ADMIN", "SYS_ADMIN"].includes(s.actor.role) ? [["rules", "settings", "Policies & capacity", "Manage rule versions and section capacity."]] : []),
    ["audit", "shield", "Audit history", "Inspect recorded actions and decisions."]
  ];
  return intro("Registration desk", role + " access · " + s.actor.department, termSelect(s)) + `
    <section class="hero"><div class="hero-content">${pill(role, "", true)}
      <h2>Keep registration moving.</h2><p>Review decisions, check available sections, and resolve requests within your access scope.</p>
      <div class="action-row">${button("Explore courses", "goto", { id: "catalog", style: "light" })}
      ${button("View audit history", "goto", { id: "audit", style: "dark-outline" })}</div></div></section>
    <div class="catalog-grid">${tiles.map(([key, name, title, copy]) => `<section class="card card-pad stack">${tile(name, "", "lg")}
      <h2>${title}</h2><p class="small muted">${copy}</p><div>${button("Open " + title.toLowerCase(), "goto", { id: key })}</div></section>`).join("")}</div>`;
}
export function catalog(s) {
  const page = s.data.catalog;
  const filters = s.filters;
  const rows = page?.items || [];
  const offset = page?.offset ?? 0;
  const count = page?.total ?? 0;
  return intro("Course catalog", "Find graduate courses and build your course plan.", termSelect(s)) +
    `<form class="card filter-bar" data-form="catalog">
      <label class="search-box">${icon("search")}<input name="q" aria-label="Search courses" placeholder="Search by course title, code, or topic" value="${h(filters.q)}"></label>
      ${select("department", "Department", [option("", "All departments", filters.department), option("CS", "Computing", filters.department), option("DATA", "Data Science", filters.department)])}
      ${select("day", "Meeting day", [option("", "Any day", filters.day), ...dayOrder.map(day => option(day, facultyDays[day], filters.day))])}
      <button type="submit" class="button primary">${icon("filter", "icon-sm")} Filter courses</button></form>
    <div class="catalog-top"><h2>${count} result${count === 1 ? "" : "s"}</h2>${canPlan(s) ? button("Open plan" + (s.plan.length ? " (" + s.plan.length + ")" : ""), "goto", { id: "plan", iconName: "bookmark" }) : ""}</div>
    ${rows.length ? `<div class="catalog-grid">${rows.map(item => courseCard(s, item)).join("")}</div>`
      : `<section class="card">${empty("No matching courses", "Try another course name or clear your filters.", { action: button("Clear filters", "clear-filters") })}</section>`}
    ${count > (page?.limit || 12) ? `<nav class="pagination" aria-label="Catalog pages">${iconButton("left", "previous-page", "Previous page")}
      <span>${offset + 1}–${Math.min(offset + rows.length, count)} of ${count}</span>${iconButton("chevron", "next-page", "Next page")}</nav>` : ""}`;
}
export function targetForm(s, caption = "Student ID") {
  if (isStudent(s) || s.actor.role === "SYS_ADMIN") return "";
  return `<form class="inline-form card card-pad" data-form="target"><label class="form-field">${caption}
    <input class="input" name="student" value="${h(s.target)}" maxlength="12" placeholder="e.g. S001" required></label>
    <button type="submit" class="button primary">${icon("search", "icon-sm")} View student</button></form>`;
}
export function plan(s) {
  return intro("Course plan", "Check eligibility and review your selections before you submit.", termSelect(s)) +
    `<div class="stack">${targetForm(s, "Register for student ID")}
    <section class="card">${section("Selected courses", s.plan.length + " " + sentence(s.plan.length) + " in this term’s plan", button("Browse catalog", "goto", { id: "catalog" }))}
      ${s.plan.length ? `<ul class="list">${s.plan.map(item => `<li class="list-row">${courseMark(item)}
       <div class="list-text"><strong>${textButton(item.title, "course-detail", item.offering.id)}</strong><span class="meta">${h(item.offering.id)} · ${h(schedule(item.offering))}</span></div>
       ${iconButton("close", "toggle-plan", "Remove " + item.title, { id: item.offering.id, style: "bare" })}</li>`).join("")}</ul>
       <div class="list-footer split-actions"><label class="checkbox"><input type="checkbox" data-change="all-or-none" ${s.allOrNone ? "checked" : ""}> Submit as all or none</label>
       <div class="action-row">${button("Check eligibility", "check-plan")}${button("Review submission", "preview-plan", { style: "primary" })}</div></div>`
       : empty("Your plan is empty", "Add sections from the course catalog or the assistant.", { action: button("Explore courses", "goto", { id: "catalog", style: "primary" }) })}</section>
     ${s.planCheck ? `<section class="card">${section("Eligibility results", "Seats are reserved only after you confirm a submission.")}
       <div class="card-pad form-grid">${batch(s, s.planCheck)}</div></section>` : ""}</div>`;
}
export function decision(s, item) {
  const missing = item.missing?.length ? `<ul class="small muted">${item.missing.map(node =>
    `<li>${h(node.code)} · Minimum ${h(Number(node.minimumGrade).toFixed(1))}${node.nextTerm ? " · " + h(node.nextTerm) : ""}</li>`).join("")}</ul>` : "";
  return `<article class="decision-card"><div class="split-actions"><strong>${h(s.items.get(item.offeringId)?.title || item.course)}</strong>${status(item.status)}</div>
    <p class="code-line">${h(item.offeringId)} · ${h(item.ruleVersion)}</p>
    ${[...(item.reasons || []), ...(item.warnings || [])].map(issue => `<div class="reason"><strong>${h(issue.message)}</strong><span>${h(issue.nextStep)}</span>
        <span class="mono">${h(issue.code)}</span></div>`).join("")}
    ${missing}</article>`;
}
export function batch(s, result) {
  const alternatives = result.alternatives;
  return result.decisions.map(item => decision(s, item)).join("") + (alternatives ? `<div class="help-block">
    <strong>Eligible alternatives</strong><p>${h(alternatives.message)}</p>
    ${alternatives.results?.length ? `<ul class="list">${alternatives.results.map(item => courseRow(s, item, { withScore: true })).join("")}</ul>`
      : Object.keys(alternatives.blockers || {}).length ? `<p>${Object.entries(alternatives.blockers).map(([code, count]) =>
        `${h(label(code))} (${count})`).join(" · ")}</p>` : ""}</div>` : "");
}
export function registration(s) {
  const account = s.account;
  const items = account?.registrations || [];
  const assignee = isStudent(s) ? "" : " for " + s.target;
  const approvals = items.filter(item => item.decision.status === "APPROVED");
  return intro(isStudent(s) ? "My registration" : "Student registrations", "Track enrollments, waitlist positions, and decisions.", termSelect(s)) +
    `<div class="stack">${targetForm(s)}<section class="card">${section("Registrations" + assignee, account ? account.credits + " enrolled credits" : "Select a student to view their registrations.",
      canPlan(s) ? button("Open course plan", "goto", { id: "plan" }) : "")}
      ${items.length ? `<div class="table-wrap"><table><thead><tr><th>Course</th><th>Status</th><th>Updated</th><th>Actions</th></tr></thead>
      <tbody>${items.map(item => registrationRow(s, item, account)).join("")}</tbody></table></div>`
      : empty("No registrations for this term", "Registration decisions will appear here.", { compact: true })}</section>
    <section class="card">${section("Class meetings", "Schedule for approved courses.")}
      ${approvals.length ? `<div class="time-list">${approvals.map(item => `<div class="time-line">${tile("calendar")}<div><strong>${h(titleOf(s, item))}</strong>
       <span class="meta">${h(schedule(s.items.get(item.offering)?.offering))}</span></div>${pill(item.decision.course)}</div>`).join("")}</div>`
       : empty("No approved course meetings", "", { compact: true })}</section></div>`;
}
function registrationRow(s, item, account) {
  const code = item.decision.status;
  const waiting = account.waitlistPositions[item.id];
  const active = ["APPROVED", "WAITLISTED", "PENDING_MANUAL_REVIEW"].includes(code);
  const reviewable = ["REJECTED", "PENDING_MANUAL_REVIEW"].includes(code);
  return `<tr><td><strong>${h(titleOf(s, item))}</strong><span class="meta">${h(item.offering)}</span></td>
    <td>${status(code)}${waiting ? `<div class="meta">Position ${waiting}</div>` : ""}</td>
    <td>${h(date(item.timestamp))}</td><td><div class="action-row">${button("Details", "decision-detail", { id: item.id, small: true })}
    ${canPlan(s) && active ? button("Withdraw", "preview-withdraw", { id: item.id, small: true, style: "ghost" }) : ""}
    ${isStudent(s) && reviewable ? button("Request review", "request-review", { id: item.id, small: true, style: "ghost" }) : ""}
    ${["BRANCH_OFFICER", "DEPT_ADMIN"].includes(s.actor.role) && reviewable ? button("Override", "direct-override", { id: item.id, small: true, style: "ghost" }) : ""}</div></td></tr>`;
}
export function record(s) {
  const grades = Object.entries(s.data.transcript || {}).sort(([a], [b]) => a.localeCompare(b));
  return intro("Academic record", "Review completed courses used by prerequisite rules.") + `
    <div class="stack">${targetForm(s)}<section class="card">${section("Transcript", grades.length + " completed " + sentence(grades.length))}
    ${grades.length ? `<div class="table-wrap"><table><thead><tr><th>Course code</th><th>Grade points</th></tr></thead>
       <tbody>${grades.map(([code, points]) => `<tr><td><strong>${h(code)}</strong></td><td>${h(Number(points).toFixed(2))} / 4.00</td></tr>`).join("")}</tbody></table></div>`
        : empty("No grades recorded", "Completed courses for the selected student will appear here.", { compact: true })}</section></div>`;
}
export function assistant(s) {
  const examples = ["Find Machine Learning", "I want Advanced Databases and Research Methods", "Show me data courses"];
  return intro("Meridian assistant", "Use natural language to find courses in the catalog.", termSelect(s)) + `
    <section class="assistant-panel card">
      <div class="hero-mini">${tile("spark", "", "lg")}<h2>What would you like to study?</h2>
        <p>Ask for a title, course code, or topic. Choose a section from the catalog matches.</p>
        <div class="action-row" aria-label="Example prompts">${examples.map(item =>
          `<button type="button" class="suggestion" data-action="assistant-example" data-id="${h(item)}">${h(item)}</button>`).join("")}</div>
      </div>
      <div class="chat-log" role="log" aria-label="Course requests">${s.chat.map(entry => `
        <p class="chat-user">${h(entry.input)}</p><div class="chat-reply">${entry.error ? exception(entry.error) :
          entry.results ? entry.results.map(result => `<div class="chat-result">
           <div class="split-actions"><strong class="small">${h(result.input)}</strong>
           ${result.status === "CONFIRM_SELECTION" ? pill("Choose a match", "amber") : result.status === "MATCH" ? pill("Catalog match", "green") : pill("No match")}
           </div>${result.matches?.length ? `<ul class="list">${result.matches.map(item => courseRow(s, item)).join("")}</ul>`
             : '<p class="meta card-pad">Try an exact course title or code.</p>'}</div>`).join("") : '<p role="status">Searching active course offerings…</p>'}</div>`).join("")}</div>
      <form class="chat-form inline-form" data-form="assistant"><label class="search-box">${icon("spark")}<input name="text" aria-label="Message Meridian"
        placeholder="Find graduate courses…" maxlength="1000" required></label>
        <button type="submit" class="button primary" ${s.chatPending ? "disabled" : ""}>${icon("send", "icon-sm")} Send</button></form>
    </section>`;
}
const fitTone = score => score >= 75 ? "green" : score >= 50 ? "amber" : "red";
const fitLabel = score => score >= 75 ? "Strong fit" : score >= 50 ? "Partial fit" : "Weak fit";
const places = item => !item.accepting ? pill("Not accepting") : item.maxStudents > item.currentStudents
  ? pill((item.maxStudents - item.currentStudents) + " open", "green", true) : pill("Full", "amber", true);
function verdict(match) {
  const chosen = match.supervisor;
  const [best, ...others] = match.ranking;
  return `<section class="card" id="match-result" tabindex="-1" aria-label="Your match">${section("Your match", match.title, pill(fitLabel(best.score) + " · " + best.score + "/100", fitTone(best.score)), "spark")}
    <div class="card-pad bordered stack">
      <div class="match-head">${tile("cap", "", "lg")}<div><h3>${h(chosen.name)}</h3><p class="meta">${h(chosen.title)} · ${h(chosen.department)}</p></div></div>
      ${best.score < 50 ? exception("No available supervisor is a close fit. This is the nearest one, so talk to your advisor before you commit.") : ""}
      <p class="match-reasoning">${h(match.reasoning)}</p>
      <div class="action-row">${chosen.areas.map(area => pill(area)).join("")}</div>
      ${others.length ? `<details><summary>Compare all ${match.ranking.length} available supervisors</summary><ul class="list">${match.ranking.map(item => `<li class="match-row">
        <div class="split-actions"><strong>${h(item.name)}</strong><span class="meta">${item.score}/100</span></div>
        <progress value="${item.score}" max="100" aria-label="Fit for ${h(item.name)}"></progress><p class="meta">${h(item.reason)}</p></li>`).join("")}</ul></details>` : ""}
      <p class="meta">Suggested by AI (${h(match.model)}) on ${h(moment(match.timestamp))}. The supervisor still has to agree.</p>
    </div></section>`;
}
export function supervisor(s) {
  const desk = s.data.desk || { supervisors: [], matches: [] };
  const available = desk.supervisors.filter(item => item.accepting && item.maxStudents > item.currentStudents);
  const shown = s.match.pending ? null : desk.matches.find(item => item.id === s.match.shown);
  return intro("Thesis supervisor", "Describe your master’s thesis and AI will find the supervisor who fits it best.") + `
    <div class="layout-pair"><div class="stack">
      <section class="card">${section("Your thesis", "Sent to an AI service with the supervisor profiles. Your name and grades are not.")}
        <form class="card-pad bordered form-grid" data-form="supervisor">
          ${desk.configured ? "" : exception("Matching is off until the administrator adds an OpenRouter API key.")}
          ${desk.mayRetainThesis ? '<p class="help-block small">The free AI provider may keep this text and train on it. Leave out anything confidential or unpublished.</p>' : ""}
          <label class="form-field">Thesis title<input class="input" name="title" minlength="5" maxlength="200" value="${h(s.match.title)}" required></label>
          <label class="form-field">Description<textarea class="input thesis-text" name="description" minlength="40" maxlength="4000"
            placeholder="What question will you answer, and which methods or data will you use?" required>${h(s.match.description)}</textarea></label>
          <div class="form-message">${s.match.error ? exception(s.match.error) : ""}</div>
          <button type="submit" class="button primary" ${s.match.pending || !desk.configured ? "disabled" : ""}>${icon("spark", "icon-sm")} ${s.match.pending ? "Finding your match…" : "Find my supervisor"}</button>
        </form></section>
      ${s.match.pending ? busy("Comparing your thesis with " + available.length + " supervisors. This can take a couple of minutes…") : shown ? verdict(shown) : ""}
      ${desk.matches.length ? `<section class="card">${section("Previous matches", "")}<ul class="list">${desk.matches.map(item => `<li class="list-row">${tile("cap")}
        <div class="list-text"><strong>${h(item.supervisor.name)}</strong><span class="meta">${h(item.title)} · ${h(moment(item.timestamp))}</span></div>
        ${button("View", "show-match", { id: item.id, small: true })}</li>`).join("")}</ul></section>` : ""}
    </div>
    <section class="card">${section("Supervisors", available.length + " of " + desk.supervisors.length + " accepting students")}
      <ul class="list">${desk.supervisors.map(item => `<li class="list-row"><div class="list-text"><strong>${h(item.name)}</strong>
        <span class="meta">${h(item.areas.join(", "))}</span></div>${places(item)}</li>`).join("")}</ul></section></div>`;
}
export function reviews(s) {
  const queue = s.data.reviews || [];
  const open = queue.filter(task => task.status === "OPEN");
  const visible = s.reviewFilter === "ALL" ? queue : open;
  return intro("Review queue", "Review assigned consent and registration exception requests.",
    select("reviewFilter", "Review status", [option("OPEN", "Open requests", s.reviewFilter), option("ALL", "All requests", s.reviewFilter)], { action: "review-filter" })) +
    `<section class="card">${section("Requests", open.length + " open for review")}
      ${visible.length ? `<div class="table-wrap"><table><thead><tr><th>Course</th><th>Student</th><th>Status</th><th>Actions</th></tr></thead>
        <tbody>${visible.map(task => `<tr><td><strong>${h(task.evidence.course)}</strong><span class="meta">${h(task.evidence.offeringId)}</span></td>
        <td>${h(task.student)}</td><td>${status(task.status)}</td><td>${button(task.status === "OPEN" ? "Review request" : "View request", "review-task",
          { id: task.id, small: true, style: task.status === "OPEN" ? "primary" : "outline" })}</td></tr>`).join("")}</tbody></table></div>`
        : empty("No requests in this queue", "Assigned tasks and exceptions appear here when submitted.")}</section>`;
}
function departmentForm(s) {
  return `<form class="inline-form card card-pad" data-form="department">
    <label class="form-field">Department code<input class="input" name="department" value="${h(s.department)}" maxlength="12" required></label>
    <button type="submit" class="button primary">Load department</button></form>`;
}
export function rules(s) {
  const history = s.data.rules || [];
  const version = history.find(policy => policy.version === s.ruleChoice) || history.find(policy => policy.active);
  return intro("Policies & capacity", "Manage registration rules and seats in your department scope.") +
    `<div class="stack">${departmentForm(s)}
      <div class="layout-pair"><section class="card">${section("Registration policy", "Validate and activate a new version for " + s.department + ".")}
        <form class="card-pad bordered form-grid" data-form="rules"><label class="form-field">Rule version
          ${select("policy", "Rule version", history.map(item => option(item.version, item.active ? item.version + " · active" : item.version,
            version?.version)), { action: "rule-version" })}</label>
          <label class="form-field">Rule source<textarea class="input rule-editor" name="source" spellcheck="false" maxlength="30000" required>${h(version?.source || "")}</textarea></label>
          <div class="form-message"></div><button type="submit" class="button primary">Validate and activate</button></form>
      </section><section class="card">${section("Offering capacity", "Capacity must cover the current enrollment.")}
        <form class="card-pad bordered form-grid" data-form="capacity">
          <label class="form-field">Offering ID<input class="input" name="offering" placeholder="CS545-DEMO-A" required></label>
          <label class="form-field">New capacity<input class="input" name="capacity" type="number" min="0" max="2147483647" required></label>
          <div class="form-message"></div><button type="submit" class="button primary">Update capacity</button></form>
      </section></div></div>`;
}
export function audit(s) {
  const audit = s.data.audit || [];
  const total = audit.length;
  const items = audit.slice(s.auditOffset, s.auditOffset + 20);
  return intro("Audit history", "Inspect registration decisions and the policy version used for them.",
    button("Refresh", "reload", { iconName: "refresh" })) + `
    <section class="card">${section("Recorded activity", total + " entries in your access scope")}
      ${items.length ? `<div class="audit-list">${items.map(item => `<div class="audit-row">${tile("activity")}<div><strong>${h(label(item.action))}</strong>
        <div class="meta">${h(item.detail?.offeringId || item.inputs?.offering || item.student)}</div></div><span class="meta">${h(item.ruleVersion || "—")}</span>
        <span class="meta">${h(moment(item.timestamp))}</span>${item.detail ? button("Details", "audit-decision", { id: item.id, small: true }) :
          pill(label(item.decision), item.decision === "FORBIDDEN" ? "red" : "")}</div>`).join("")}</div>`
        : empty("No recorded activity", "Requests, registration decisions, and scoped denials appear here when recorded.")}`
        + (total > 20 ? `<nav class="pagination" aria-label="Audit pages">${iconButton("left", "past-audit", "Newer events")}
        <span>${s.auditOffset + 1}–${Math.min(s.auditOffset + items.length, total)} of ${total}</span>${iconButton("chevron", "next-audit", "Older events")}</nav>` : "") + "</section>";
}
export function renderPage(s) {
  if (s.pending) return busy("Loading " + pages[s.page][0].toLowerCase() + "…");
  if (s.error) {
    const controls = ["registration", "record"].includes(s.page) ? targetForm(s) : s.page === "rules" ? departmentForm(s) : "";
    return intro(pages[s.page][0], "Use your workspace access to continue.") + `<div class="stack">${controls}
      <section class="card">${empty("Couldn’t open this view", s.error,
      { iconName: "alert", action: button("Try again", "reload", { style: "primary" }) })}</section></div>`;
  }
  return { overview, catalog, assistant, plan, registration, record, supervisor, reviews, rules, audit }[s.page](s);
}

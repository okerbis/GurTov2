/* ============================================================
   IdeaPanel — AI review board for your idea
   Vanilla JS, no build step, persists to localStorage.

   Two review modes:
   - Heuristic (default): scans your answers for signals (vague
     customer, missing business model, unnamed competitors,
     regulatory/hardware complexity, etc.) and turns them into
     per-reviewer scores, bullets, and a tough question.
   - AI mode (opt-in, Settings): calls OpenAI or Anthropic
     directly from the browser with your own API key and asks it
     to role-play the same panel. Falls back to heuristic mode on
     any failure.
   ============================================================ */

const STORAGE_KEY = 'ideapanel:v1';

const AGENTS = [
  { id: 'skeptic', name: 'The Skeptic', emoji: '🧨', tint: 'berry', role: 'Tries to kill your idea before the market does.' },
  { id: 'investor', name: 'The Investor', emoji: '💼', tint: 'brass', role: 'Sizes the market and judges if this is fundable.' },
  { id: 'customer', name: 'The Target Customer', emoji: '🙋', tint: 'sky', role: 'Decides if this is worth their money and attention.' },
  { id: 'marketer', name: 'The Growth Marketer', emoji: '📣', tint: 'violet', role: "Judges positioning and how you'd actually get users." },
  { id: 'operator', name: 'The Operator', emoji: '⚙️', tint: 'forest', role: 'Weighs whether this can actually be built and run.' },
  { id: 'analyst', name: 'The Competitor Analyst', emoji: '🔍', tint: 'teal', role: 'Maps who else already does this, and how easily.' },
];
const AGENTS_BY_ID = Object.fromEntries(AGENTS.map(a => [a.id, a]));

// ---------------------------------------------------------------
// State
// ---------------------------------------------------------------

function defaultState() {
  return {
    version: 1,
    settings: {
      theme: 'auto',
      seenWelcome: false,
      lastAgentIds: AGENTS.map(a => a.id),
      aiEnabled: false,
      aiProvider: 'openai',
      aiModel: '',
      aiKey: '',
    },
    reviews: [],
    currentReviewId: null,
  };
}

let state = loadState();

function loadState() {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return defaultState();
    const parsed = JSON.parse(raw);
    const merged = Object.assign(defaultState(), parsed, {
      settings: Object.assign(defaultState().settings, parsed.settings || {}),
      reviews: Array.isArray(parsed.reviews) ? parsed.reviews : [],
    });
    merged.reviews.forEach(r => { if (!Array.isArray(r.checkedQuestions)) r.checkedQuestions = []; });
    return merged;
  } catch (e) {
    console.error('Failed to load state', e);
    return defaultState();
  }
}

function saveState() {
  localStorage.setItem(STORAGE_KEY, JSON.stringify(state));
}

function uid() {
  return Date.now().toString(36) + Math.random().toString(36).slice(2, 8);
}

// ---------------------------------------------------------------
// Small helpers
// ---------------------------------------------------------------

function clamp(n, min, max) { return Math.max(min, Math.min(max, n)); }

function hashStr(s) {
  let h = 0;
  for (let i = 0; i < s.length; i++) h = (h * 31 + s.charCodeAt(i)) | 0;
  return Math.abs(h);
}

function pick(seed, arr) { return arr[hashStr(seed) % arr.length]; }

function wc(s) { return (s || '').trim().split(/\s+/).filter(Boolean).length; }

function quote(s, n = 80) {
  s = (s || '').trim();
  if (!s) return '';
  return s.length > n ? s.slice(0, n).trim() + '…' : s;
}

function val(id) { return document.getElementById(id).value; }

function formatDate(ts) {
  const d = new Date(ts);
  return d.toLocaleDateString(undefined, { month: 'short', day: 'numeric', year: 'numeric' }) +
    ' · ' + d.toLocaleTimeString(undefined, { hour: 'numeric', minute: '2-digit' });
}

function slug(s) {
  return (s || '').toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/(^-|-$)/g, '') || 'idea';
}

function safeUrl(url) {
  try {
    const u = new URL(url);
    if (u.protocol === 'http:' || u.protocol === 'https:') return u.href;
  } catch (e) { /* not a valid absolute URL */ }
  return null;
}

// Safe DOM builder — never uses innerHTML for dynamic/user content,
// so idea text, AI responses, or an imported backup can never inject markup.
function h(tag, attrs = {}, children = []) {
  const node = document.createElement(tag);
  Object.entries(attrs).forEach(([k, v]) => {
    if (v === undefined || v === null || v === false) return;
    if (k === 'class') node.className = v;
    else if (k.startsWith('on') && typeof v === 'function') node.addEventListener(k.slice(2), v);
    else node.setAttribute(k, v === true ? '' : v);
  });
  const kids = Array.isArray(children) ? children : [children];
  kids.forEach(c => {
    if (c === null || c === undefined) return;
    node.appendChild(typeof c === 'string' || typeof c === 'number' ? document.createTextNode(String(c)) : c);
  });
  return node;
}

// ---------------------------------------------------------------
// Heuristic scoring engine
// ---------------------------------------------------------------

function extractSignals(idea) {
  const text = [idea.problem, idea.customer, idea.solution, idea.businessModel, idea.differentiator]
    .filter(Boolean).join(' ').toLowerCase();
  const customerLower = (idea.customer || '').toLowerCase();
  return {
    problemWC: wc(idea.problem),
    customerWC: wc(idea.customer),
    solutionWC: wc(idea.solution),
    diffWC: wc(idea.differentiator),
    taglineWC: wc(idea.tagline),
    vagueCustomer: /\b(everyone|anyone|everybody|all people|general public|anybody|all ages)\b/.test(customerLower) || wc(idea.customer) < 3,
    pricingMentioned: /\$|subscription|per month|per user|freemium|commission|advertising|\bads\b|licensing fee|% fee|percent fee|one-?time (fee|purchase)|pay(ing)? customers?/.test(text),
    bizModelNamed: /subscription|saas|marketplace|commission|transaction fee|freemium|advertising|\bads\b|licensing|one-?time purchase|enterprise contract|affiliate|pay[- ]per[- ]use/.test((idea.businessModel || '').toLowerCase()),
    differentiatorGiven: wc(idea.differentiator) >= 4,
    competitionNamed: /\bunlike\b|\bvs\.?\b|compared to|instead of|competitor|alternative(s)?|incumbent/.test(text),
    regulated: /health|medical|patient|finance|bank|insurance|legal\b|lawyer|children|kids under|crypto|cannabis|alcohol|firearm|gambling|hipaa|gdpr/.test(text),
    hardware: /hardware|physical device|manufactur|wearable|\biot\b|sensor\b/.test(text),
    twoSided: /marketplace|match(ing)? (buyers|sellers)|both sides of|drivers and riders|hosts and guests|supply and demand/.test(text),
    networkEffects: /network effect|more users? (join|the better)|viral|community[- ]driven|the more people/.test(text),
    moat: /patent|proprietary|exclusive (data|deal|partnership)|data moat|trade secret|\bip\b/.test(text),
    urgency: /painful|frustrat|wastes? (time|money)|lose money|urgent|critical|every ?day|daily basis|hate|annoying|nightmare/.test(text),
    willingnessToPay: /pay(ing)? for|willing to pay|already pay|charge (them|customers)|paying customers|revenue (today|already)/.test(text),
    hasRevenue: /paying customers|already have (revenue|customers|users)|beta users|live users/.test(text) || idea.stage === 'revenue',
    stage: idea.stage,
  };
}

const AGENT_REVIEWERS = {
  skeptic: reviewSkeptic,
  investor: reviewInvestor,
  customer: reviewCustomer,
  marketer: reviewMarketer,
  operator: reviewOperator,
  analyst: reviewAnalyst,
};

function reviewSkeptic(idea, sig) {
  let score = 60;
  const bullets = [];
  const seed = idea.id + 'skeptic';

  if (sig.vagueCustomer) {
    score -= 14;
    bullets.push({ type: 'concern', text: pick(seed + 'a', [
      `"${quote(idea.customer)}" is too broad. If the customer is everyone, the marketing budget is infinite and the message is nobody's.`,
      `A customer description this wide usually means nobody has been interviewed yet. Narrow it to one persona you could find and talk to this week.`,
    ]) });
  } else {
    score += 6;
  }

  if (sig.regulated) {
    score -= 14;
    bullets.push({ type: 'concern', text: pick(seed + 'b', [
      `This sits in a regulated space. Compliance, liability, or licensing will slow you down more than any competitor will.`,
      `Regulated industries punish speed. Have you scoped the actual legal/compliance burden, or is that a "later" problem?`,
    ]) });
  }

  if (sig.hardware) {
    score -= 10;
    bullets.push({ type: 'concern', text: `Physical hardware means slower iteration cycles, inventory risk, and a much higher capital bar than software alone.` });
  }

  if (sig.twoSided) {
    score -= 10;
    bullets.push({ type: 'concern', text: `Two-sided marketplaces live or die on the cold-start problem. What gets side A to show up before side B exists?` });
  }

  if (!sig.differentiatorGiven) {
    score -= 10;
    bullets.push({ type: 'concern', text: pick(seed + 'c', [
      `No real differentiation was given. "Nobody else does this" is rarely true — the honest version is usually "nobody's done it well yet," which is a different pitch.`,
      `Without a stated wedge, assume an incumbent with 10x your resources could ship this in a quarter. What stops them?`,
    ]) });
  } else {
    score += 6;
    bullets.push({ type: 'strength', text: `There's a stated angle on differentiation ("${quote(idea.differentiator)}") — that's a real starting point, not just enthusiasm.` });
  }

  if (sig.problemWC >= 20 && sig.urgency) {
    score += 10;
    bullets.push({ type: 'strength', text: `The problem is described with real urgency, not just "would be nice to have." That's the harder thing to fake.` });
  } else if (sig.problemWC < 10) {
    score -= 8;
    bullets.push({ type: 'concern', text: `The problem statement is thin. If you can't describe the pain in more than a sentence, you probably haven't felt it firsthand yet.` });
  }

  score = clamp(score, 5, 96);
  const toughQuestion = pick(seed + 'q', [
    `What would have to be true for this to fail even if you executed perfectly?`,
    `If a well-funded incumbent copied this next month, what would still be yours?`,
    `What's the single riskiest assumption here, and how would you find out you're wrong in a week, not a year?`,
  ]);
  return { score, bullets, toughQuestion };
}

function reviewInvestor(idea, sig) {
  let score = 55;
  const bullets = [];
  const seed = idea.id + 'investor';

  if (sig.bizModelNamed) {
    score += 12;
    bullets.push({ type: 'strength', text: `A named business model gives something concrete to underwrite — most first-time pitches skip this entirely.` });
  } else {
    score -= 14;
    bullets.push({ type: 'concern', text: `No business model is named. "We'll figure out monetization later" is the single most common reason investor conversations end early.` });
  }

  if (sig.pricingMentioned) {
    score += 8;
  } else {
    score -= 6;
    bullets.push({ type: 'concern', text: `There's no signal on price point. Even a rough number ("$29/mo", "8% take rate") makes the model feel real instead of aspirational.` });
  }

  if (sig.hasRevenue) {
    score += 16;
    bullets.push({ type: 'strength', text: `Existing paying customers change everything — this is no longer a bet on an idea, it's a bet on a growth curve.` });
  } else if (sig.stage === 'idea') {
    score -= 6;
    bullets.push({ type: 'concern', text: `Pre-anything stage means the score here is really a bet on the team and the market, not on evidence.` });
  }

  if (sig.moat) {
    score += 10;
    bullets.push({ type: 'strength', text: `There's language pointing at defensibility (data, exclusivity, network effects) — that's what turns a good product into a good investment.` });
  } else {
    score -= 8;
    bullets.push({ type: 'concern', text: `No defensibility was mentioned. What stops this from becoming a commodity the moment it works?` });
  }

  if (sig.networkEffects) score += 6;

  if (sig.vagueCustomer) {
    score -= 8;
    bullets.push({ type: 'concern', text: `A vague customer makes market sizing impossible. "TAM: everyone" is a red flag, not a selling point.` });
  }

  score = clamp(score, 5, 96);
  const toughQuestion = pick(seed + 'q', [
    `Walk me through how this gets to $10M in annual revenue — what has to grow, and what breaks first?`,
    `Why is now the right time for this, and not two years ago or two years from now?`,
    `What does this look like at 100x the current scale — does the model still work, or does something structural change?`,
  ]);
  return { score, bullets, toughQuestion };
}

function reviewCustomer(idea, sig) {
  let score = 55;
  const bullets = [];
  const seed = idea.id + 'customer';

  if (sig.urgency) {
    score += 14;
    bullets.push({ type: 'strength', text: `The problem is described as something that actually hurts, not just a mild inconvenience. That's the bar for "I'll switch tools for this."` });
  } else {
    score -= 12;
    bullets.push({ type: 'concern', text: `Nothing here reads as urgent. If it's a "nice to have," it loses to whatever the customer already does — including nothing.` });
  }

  if (sig.willingnessToPay) {
    score += 12;
    bullets.push({ type: 'strength', text: `There's a direct signal that people would pay for this, which is the hardest thing to fake in a pitch.` });
  } else {
    score -= 8;
    bullets.push({ type: 'concern', text: `No evidence anyone would actually open their wallet. Wanting a solution and paying for one are very different bars.` });
  }

  if (sig.vagueCustomer) {
    score -= 14;
    bullets.push({ type: 'concern', text: `"${quote(idea.customer) || 'the target customer'}" doesn't sound like one person. As a customer, I need to see myself specifically in this description to care.` });
  } else {
    score += 8;
    bullets.push({ type: 'strength', text: `The target customer is specific enough that I can picture who this is actually for.` });
  }

  if (sig.solutionWC < 12) {
    score -= 8;
    bullets.push({ type: 'concern', text: `The solution is described thinly. As a customer I still don't know what I'd actually click, download, or sign up for.` });
  }

  score = clamp(score, 5, 96);
  const toughQuestion = pick(seed + 'q', [
    `What am I doing today instead of this, and why would I actually stop doing that?`,
    `What's the very first thing I'd have to do to get value — and how long until I feel it?`,
    `If this disappeared tomorrow, would I actually miss it, or just shrug?`,
  ]);
  return { score, bullets, toughQuestion };
}

function reviewMarketer(idea, sig) {
  let score = 55;
  const bullets = [];
  const seed = idea.id + 'marketer';

  if (sig.differentiatorGiven) {
    score += 12;
    bullets.push({ type: 'strength', text: `There's a clear angle to lead with in messaging: "${quote(idea.differentiator)}". That's a headline, not just a feature list.` });
  } else {
    score -= 14;
    bullets.push({ type: 'concern', text: `Without a sharp differentiator, every ad and landing page defaults to "better, faster, easier" — which is what every competitor also says.` });
  }

  if (sig.networkEffects) {
    score += 10;
    bullets.push({ type: 'strength', text: `There's a built-in growth loop hinted at here (network or community effects) — that's cheaper than paid acquisition long-term.` });
  } else {
    score -= 6;
    bullets.push({ type: 'concern', text: `No obvious viral or word-of-mouth loop. Growth will likely have to be bought, which is expensive and fragile.` });
  }

  if (sig.vagueCustomer) {
    score -= 12;
    bullets.push({ type: 'concern', text: `A broad target customer means no single channel or message will efficiently reach them. Riches are in the niches.` });
  } else {
    score += 8;
    bullets.push({ type: 'strength', text: `A specific target customer means specific channels — you can name where they already hang out.` });
  }

  if (sig.taglineWC >= 3 && sig.taglineWC <= 20) score += 4;

  score = clamp(score, 5, 96);
  const toughQuestion = pick(seed + 'q', [
    `If you had $500 and one week, which single channel would you bet it on, and why that one?`,
    `What's the one sentence that makes a stranger stop scrolling and pay attention?`,
    `Where do your first 100 customers actually come from — name the specific place they already hang out?`,
  ]);
  return { score, bullets, toughQuestion };
}

function reviewOperator(idea, sig) {
  let score = 60;
  const bullets = [];
  const seed = idea.id + 'operator';

  if (sig.regulated) {
    score -= 16;
    bullets.push({ type: 'concern', text: `Operating in a regulated area adds real overhead: compliance processes, possibly licensing, and slower ship cycles for anything customer-facing.` });
  }
  if (sig.hardware) {
    score -= 14;
    bullets.push({ type: 'concern', text: `Physical products mean supply chains, manufacturing partners, returns, and support — a fundamentally different, slower operating model than pure software.` });
  }
  if (sig.twoSided) {
    score -= 10;
    bullets.push({ type: 'concern', text: `Running a two-sided marketplace means operating and moderating two very different user experiences at once, often before there's revenue to fund either.` });
  }
  if (!sig.regulated && !sig.hardware && !sig.twoSided) {
    score += 12;
    bullets.push({ type: 'strength', text: `This looks operationally lean — no regulatory, hardware, or marketplace cold-start burden weighing it down.` });
  }
  if (sig.stage === 'launched' || sig.stage === 'revenue') {
    score += 10;
    bullets.push({ type: 'strength', text: `Already being run in the real world, even at small scale, tells you far more about operational load than any plan does.` });
  } else if (sig.stage === 'idea') {
    score -= 4;
  }
  if (sig.solutionWC < 10) {
    score -= 8;
    bullets.push({ type: 'concern', text: `The solution description is too thin to tell what actually has to be built and maintained day to day.` });
  }

  score = clamp(score, 5, 96);
  const toughQuestion = pick(seed + 'q', [
    `What breaks first if you 10x your users overnight — support, infrastructure, or your own time?`,
    `What's the one operational task you'd have to do manually at first that absolutely will not scale?`,
    `Who's the second hire, and what do they take off your plate that's currently the biggest bottleneck?`,
  ]);
  return { score, bullets, toughQuestion };
}

function reviewAnalyst(idea, sig) {
  let score = 55;
  const bullets = [];
  const seed = idea.id + 'analyst';

  if (sig.competitionNamed) {
    score += 14;
    bullets.push({ type: 'strength', text: `Alternatives are acknowledged directly, which means the positioning has actually been tested against reality, not just built in a vacuum.` });
  } else {
    score -= 16;
    bullets.push({ type: 'concern', text: `No competitors or alternatives are named. In almost every market, "no competition" means either it's not worth doing, or the research hasn't happened yet.` });
  }

  if (sig.moat) {
    score += 10;
    bullets.push({ type: 'strength', text: `There's at least a stated reason this would be hard to copy — that matters more than being first.` });
  } else {
    score -= 10;
    bullets.push({ type: 'concern', text: `If this works, assume it gets copied within a quarter. What's the plan for the version 2 of this that a competitor ships?` });
  }

  if (sig.networkEffects) score += 6;

  if (sig.hardware || sig.regulated) {
    score += 6;
    bullets.push({ type: 'strength', text: `Regulatory or hardware complexity, while painful operationally, also raises the bar for copycats — that's a real, if double-edged, moat.` });
  }

  score = clamp(score, 5, 96);
  const toughQuestion = pick(seed + 'q', [
    `Name the closest existing alternative — including "doing it manually" or "a spreadsheet" — and say exactly why someone switches.`,
    `If a well-known player in this space added your core feature next quarter, what would still be yours?`,
    `Who tried this before and stopped? What did they learn that you'd need to not repeat?`,
  ]);
  return { score, bullets, toughQuestion };
}

function averageScore(agents, agentIds) {
  const scores = agentIds.map(id => agents[id].score);
  return scores.reduce((a, b) => a + b, 0) / scores.length;
}

function overallLabel(score) {
  if (score >= 80) return 'Strong Signal';
  if (score >= 65) return 'Promising, Needs Sharpening';
  if (score >= 45) return 'Mixed — Real Gaps to Close';
  return 'High Risk — Rethink Core Assumptions';
}

function overallSummary(score, idea) {
  const name = idea.name || 'This idea';
  if (score >= 80) return `${name} holds up well across the panel. The open questions below are worth answering, but nothing here looks disqualifying.`;
  if (score >= 65) return `${name} has real potential, but at least one reviewer found a gap worth closing before you invest more time.`;
  if (score >= 45) return `${name} has some genuine strengths, but the panel found enough open questions that this needs more work before it's investable or buildable with confidence.`;
  return `The panel found significant gaps in ${name}. That doesn't mean stop — it means the core assumptions need rethinking first.`;
}

function scoreBand(score) {
  if (score >= 80) return 'strong';
  if (score >= 65) return 'good';
  if (score >= 45) return 'mixed';
  return 'risk';
}

function collectTop(agents, agentIds, type, n) {
  const sorted = [...agentIds].sort((a, b) => type === 'strength' ? agents[b].score - agents[a].score : agents[a].score - agents[b].score);
  const items = [];
  for (const id of sorted) {
    for (const b of agents[id].bullets) {
      if (b.type === type) items.push({ agentId: id, text: b.text });
    }
    if (items.length >= n) break;
  }
  return items.slice(0, n);
}

function deriveAggregate(agents, agentIds) {
  return {
    strengths: collectTop(agents, agentIds, 'strength', 5),
    redFlags: collectTop(agents, agentIds, 'concern', 5),
    nextQuestions: agentIds.map(id => ({ agentId: id, question: agents[id].toughQuestion })),
  };
}

function runHeuristicReview(idea, agentIds) {
  const sig = extractSignals(idea);
  const agents = {};
  agentIds.forEach(id => { agents[id] = AGENT_REVIEWERS[id](idea, sig); });
  const overallScore = Math.round(averageScore(agents, agentIds));
  return {
    overall: { score: overallScore, label: overallLabel(overallScore), summary: overallSummary(overallScore, idea) },
    agents,
  };
}

// ---------------------------------------------------------------
// Optional AI mode — calls the provider directly from the browser
// ---------------------------------------------------------------

function buildAIPrompt(idea, agentIds) {
  const agentDescs = agentIds.map(id => `- id "${id}" (${AGENTS_BY_ID[id].name}): ${AGENTS_BY_ID[id].role}`).join('\n');
  return `You are simulating a panel of ${agentIds.length} independent reviewers evaluating a startup/product idea. Each reviewer has a distinct persona:
${agentDescs}

Idea:
Name: ${idea.name}
Tagline: ${idea.tagline || '(none given)'}
Stage: ${idea.stage}
Problem: ${idea.problem}
Target customer: ${idea.customer}
Solution: ${idea.solution}
Business model: ${idea.businessModel || '(none given)'}
Differentiator: ${idea.differentiator || '(none given)'}

For EACH reviewer, give a blunt, specific, non-generic critique grounded in what was actually written above. Reference specifics from the idea text where relevant. Be constructively harsh — do not just praise.

Respond with ONLY valid JSON, no markdown fences, no commentary, matching exactly this shape:
{
  "agents": {
    "<agentId>": { "score": <0-100 integer>, "bullets": [ { "type": "strength or concern", "text": "one or two sentences" }, ... 2 to 4 bullets ], "toughQuestion": "one sharp question this persona would ask" }
  },
  "overall": { "score": <0-100 integer, roughly the average but you may weight it>, "label": "a short label like 'Strong Signal' or 'High Risk'", "summary": "2-3 sentence overall verdict" }
}

Include an entry under "agents" for every id listed above, and nothing else.`;
}

async function callOpenAI(prompt, settings) {
  const model = settings.aiModel || 'gpt-4o-mini';
  const res = await fetch('https://api.openai.com/v1/chat/completions', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'Authorization': `Bearer ${settings.aiKey}` },
    body: JSON.stringify({
      model,
      messages: [{ role: 'user', content: prompt }],
      temperature: 0.7,
      response_format: { type: 'json_object' },
    }),
  });
  if (!res.ok) {
    const t = await res.text().catch(() => '');
    throw new Error(`OpenAI API error ${res.status}: ${t.slice(0, 200)}`);
  }
  const data = await res.json();
  const content = data.choices && data.choices[0] && data.choices[0].message && data.choices[0].message.content;
  if (!content) throw new Error('No content in OpenAI response');
  return content;
}

async function callAnthropic(prompt, settings) {
  const model = settings.aiModel || 'claude-3-5-haiku-latest';
  const res = await fetch('https://api.anthropic.com/v1/messages', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      'x-api-key': settings.aiKey,
      'anthropic-version': '2023-06-01',
      'anthropic-dangerous-direct-browser-access': 'true',
    },
    body: JSON.stringify({
      model,
      max_tokens: 2500,
      messages: [{ role: 'user', content: prompt }],
    }),
  });
  if (!res.ok) {
    const t = await res.text().catch(() => '');
    throw new Error(`Anthropic API error ${res.status}: ${t.slice(0, 200)}`);
  }
  const data = await res.json();
  const content = data.content && data.content[0] && data.content[0].text;
  if (!content) throw new Error('No content in Anthropic response');
  return content;
}

function extractJSON(text) {
  let t = text.trim().replace(/^```(json)?/i, '').replace(/```$/, '').trim();
  const start = t.indexOf('{');
  const end = t.lastIndexOf('}');
  if (start === -1 || end === -1) throw new Error('No JSON object found in AI response');
  return JSON.parse(t.slice(start, end + 1));
}

async function runAIReview(idea, agentIds, settings) {
  const prompt = buildAIPrompt(idea, agentIds);
  const raw = settings.aiProvider === 'anthropic' ? await callAnthropic(prompt, settings) : await callOpenAI(prompt, settings);
  const parsed = extractJSON(raw);
  if (!parsed.agents || !parsed.overall) throw new Error('Malformed AI response shape');

  const sig = extractSignals(idea);
  const agents = {};
  agentIds.forEach(id => {
    const a = parsed.agents[id];
    if (a && typeof a.score === 'number' && Array.isArray(a.bullets)) {
      agents[id] = {
        score: clamp(Math.round(a.score), 0, 100),
        bullets: a.bullets.filter(b => b && b.text).map(b => ({ type: b.type === 'strength' ? 'strength' : 'concern', text: String(b.text) })),
        toughQuestion: a.toughQuestion ? String(a.toughQuestion) : AGENT_REVIEWERS[id](idea, sig).toughQuestion,
      };
    } else {
      agents[id] = AGENT_REVIEWERS[id](idea, sig);
    }
  });

  const overallScoreRaw = typeof parsed.overall.score === 'number' ? parsed.overall.score : averageScore(agents, agentIds);
  const overall = {
    score: clamp(Math.round(overallScoreRaw), 0, 100),
    label: parsed.overall.label ? String(parsed.overall.label) : overallLabel(overallScoreRaw),
    summary: parsed.overall.summary ? String(parsed.overall.summary) : overallSummary(overallScoreRaw, idea),
  };
  return { overall, agents };
}

// ---------------------------------------------------------------
// Orchestration
// ---------------------------------------------------------------

async function handleRunPanel(agentIds, ideaFields) {
  const idea = Object.assign({ id: uid(), createdAt: Date.now() }, ideaFields);
  setRunButtonLoading(true);

  let result;
  let aiUsed = false;
  let aiError = null;
  const settings = state.settings;

  if (settings.aiEnabled && settings.aiKey) {
    try {
      result = await runAIReview(idea, agentIds, settings);
      aiUsed = true;
    } catch (e) {
      aiError = e.message || String(e);
      result = runHeuristicReview(idea, agentIds);
    }
  } else {
    result = runHeuristicReview(idea, agentIds);
  }

  const aggregate = deriveAggregate(result.agents, agentIds);
  const review = {
    id: idea.id,
    createdAt: idea.createdAt,
    idea,
    agentIds,
    aiUsed,
    checkedQuestions: [],
    results: Object.assign({ overall: result.overall, agents: result.agents }, aggregate),
  };

  state.reviews.unshift(review);
  state.currentReviewId = review.id;
  saveState();
  setRunButtonLoading(false);

  if (aiError) showToast(`AI review failed (${aiError}) — showed the built-in heuristic panel instead.`, 5000);
  else if (aiUsed) showToast('Panel review generated by AI.');
  else showToast('Panel review complete.');

  navigateTo('results');
}

function setRunButtonLoading(loading) {
  const btn = document.getElementById('run-panel-btn');
  btn.disabled = loading;
  btn.textContent = loading ? 'Convening the panel…' : 'Run panel review →';
}

// ---------------------------------------------------------------
// Rendering — agent picker
// ---------------------------------------------------------------

function getSelectedAgentIds() {
  return Array.from(document.querySelectorAll('#agent-picker input:checked')).map(i => i.value);
}

function renderAgentPicker() {
  const wrap = document.getElementById('agent-picker');
  wrap.innerHTML = '';
  const selected = state.settings.lastAgentIds && state.settings.lastAgentIds.length
    ? state.settings.lastAgentIds
    : AGENTS.map(a => a.id);

  AGENTS.forEach(agent => {
    const checked = selected.includes(agent.id);
    const card = h('label', { class: `agent-pick-card tint-${agent.tint}` + (checked ? ' checked' : '') });
    const input = h('input', { type: 'checkbox', value: agent.id });
    input.checked = checked;
    input.addEventListener('change', () => card.classList.toggle('checked', input.checked));
    const textWrap = h('span', { class: 'agent-pick-text' }, [
      h('strong', {}, agent.name),
      h('small', {}, agent.role),
    ]);
    card.appendChild(input);
    card.appendChild(h('span', { class: 'agent-pick-emoji' }, agent.emoji));
    card.appendChild(textWrap);
    wrap.appendChild(card);
  });
}

// ---------------------------------------------------------------
// Rendering — results screen
// ---------------------------------------------------------------

function renderResults() {
  const review = state.reviews.find(r => r.id === state.currentReviewId);
  const empty = document.getElementById('results-empty');
  const content = document.getElementById('results-content');
  if (!review) {
    empty.hidden = false;
    content.hidden = true;
    return;
  }
  empty.hidden = true;
  content.hidden = false;

  renderIdeaHeaderCard(review);
  renderVerdictBanner(review);
  renderScoreBars(review);
  renderAgentCards(review);
  renderAggregateSection(review);
  renderResultsActions(review);
}

function stageLabel(stage) {
  return { idea: 'Just an idea', prototype: 'Prototype', launched: 'Launched', revenue: 'Paying customers' }[stage] || stage;
}

function renderIdeaHeaderCard(review) {
  const wrap = document.getElementById('idea-header-card');
  wrap.innerHTML = '';
  wrap.appendChild(h('div', { class: 'idea-header-top' }, [
    h('h2', {}, review.idea.name || 'Untitled idea'),
    h('span', { class: `stage-badge stage-${review.idea.stage}` }, stageLabel(review.idea.stage)),
  ]));
  if (review.idea.tagline) wrap.appendChild(h('p', { class: 'idea-header-tagline' }, review.idea.tagline));
  wrap.appendChild(h('span', { class: 'idea-header-date' }, `Reviewed ${formatDate(review.createdAt)} · ${review.aiUsed ? 'AI panel' : 'heuristic panel'}`));
  const safe = safeUrl(review.idea.url);
  if (safe) wrap.appendChild(h('a', { class: 'idea-header-link', href: safe, target: '_blank', rel: 'noopener noreferrer' }, safe));
}

function renderVerdictBanner(review) {
  const wrap = document.getElementById('verdict-banner');
  wrap.innerHTML = '';
  wrap.className = `verdict-banner band-${scoreBand(review.results.overall.score)}`;
  wrap.appendChild(h('div', { class: 'verdict-score' }, String(review.results.overall.score)));
  wrap.appendChild(h('div', { class: 'verdict-text' }, [
    h('strong', {}, review.results.overall.label),
    h('p', {}, review.results.overall.summary),
  ]));
}

function renderScoreBars(review) {
  const wrap = document.getElementById('score-bars');
  wrap.innerHTML = '';
  review.agentIds.forEach(id => {
    const agent = AGENTS_BY_ID[id];
    const r = review.results.agents[id];
    const fill = h('span', { class: 'score-bar-fill' });
    fill.style.width = `${r.score}%`;
    const track = h('span', { class: 'score-bar-track' }, fill);
    const row = h('a', { class: `score-bar-row tint-${agent.tint}`, href: `#agent-card-${id}` }, [
      h('span', { class: 'score-bar-label' }, `${agent.emoji} ${agent.name}`),
      track,
      h('span', { class: 'score-bar-value' }, String(r.score)),
    ]);
    wrap.appendChild(row);
  });
}

function renderAgentCards(review) {
  const wrap = document.getElementById('agent-cards');
  wrap.innerHTML = '';
  review.agentIds.forEach(id => {
    const agent = AGENTS_BY_ID[id];
    const r = review.results.agents[id];
    const card = h('div', { class: `agent-card tint-${agent.tint}`, id: `agent-card-${id}` });

    card.appendChild(h('div', { class: 'agent-card-head' }, [
      h('span', { class: 'agent-card-emoji' }, agent.emoji),
      h('div', { class: 'agent-card-head-text' }, [
        h('strong', {}, agent.name),
        h('small', {}, agent.role),
      ]),
      h('span', { class: `score-chip band-${scoreBand(r.score)}` }, String(r.score)),
    ]));

    const list = h('ul', { class: 'bullet-list' });
    r.bullets.forEach(b => {
      list.appendChild(h('li', { class: `bullet-${b.type}` }, [
        h('span', { class: 'bullet-icon' }, b.type === 'strength' ? '✅' : '⚠️'),
        h('span', {}, b.text),
      ]));
    });
    card.appendChild(list);

    card.appendChild(h('div', { class: 'tough-question' }, [
      h('span', { class: 'tough-question-label' }, '🎯 Toughest question'),
      h('p', {}, r.toughQuestion),
    ]));

    wrap.appendChild(card);
  });
}

function renderAggregateSection(review) {
  const wrap = document.getElementById('aggregate-section');
  wrap.innerHTML = '';

  const strengths = review.results.strengths.length ? review.results.strengths : [{ text: 'No standout strengths surfaced yet — that in itself is worth sitting with.' }];
  const strengthsCard = h('div', { class: 'aggregate-card strengths' }, [
    h('h3', {}, '✅ Top strengths'),
    h('ul', {}, strengths.map(s => h('li', {}, s.text))),
  ]);
  wrap.appendChild(strengthsCard);

  const redFlags = review.results.redFlags.length ? review.results.redFlags : [{ text: 'No major red flags surfaced by this panel.' }];
  const flagsCard = h('div', { class: 'aggregate-card flags' }, [
    h('h3', {}, '⚠️ Red flags'),
    h('ul', {}, redFlags.map(f => h('li', {}, f.text))),
  ]);
  wrap.appendChild(flagsCard);

  const qList = h('ul', { class: 'checklist' });
  review.results.nextQuestions.forEach((q, i) => {
    const agent = AGENTS_BY_ID[q.agentId];
    const checked = review.checkedQuestions.includes(i);
    const li = h('li', { class: checked ? 'checked' : '' });
    const cb = h('input', { type: 'checkbox' });
    cb.checked = checked;
    cb.addEventListener('change', () => {
      const idx = review.checkedQuestions.indexOf(i);
      if (cb.checked && idx === -1) review.checkedQuestions.push(i);
      if (!cb.checked && idx !== -1) review.checkedQuestions.splice(idx, 1);
      li.classList.toggle('checked', cb.checked);
      saveState();
    });
    li.appendChild(cb);
    li.appendChild(h('span', {}, [h('strong', {}, `${agent.emoji} `), q.question]));
    qList.appendChild(li);
  });
  const qCard = h('div', { class: 'aggregate-card questions' }, [
    h('h3', {}, '🧭 Questions to answer next'),
    qList,
  ]);
  wrap.appendChild(qCard);
}

function renderResultsActions(review) {
  const wrap = document.getElementById('results-actions');
  wrap.innerHTML = '';
  const mdBtn = h('button', { class: 'btn btn-secondary' }, '⬇️ Export Markdown');
  mdBtn.addEventListener('click', () => exportReviewMarkdown(review));
  const jsonBtn = h('button', { class: 'btn btn-secondary' }, '⬇️ Export JSON');
  jsonBtn.addEventListener('click', () => exportReviewJSON(review));
  const againBtn = h('button', { class: 'btn btn-secondary' }, '↻ Edit & run again');
  againBtn.addEventListener('click', () => loadIdeaIntoForm(review.idea, review.agentIds));
  const delBtn = h('button', { class: 'btn btn-danger' }, '🗑 Delete');
  delBtn.addEventListener('click', () => confirmDeleteReview(review.id));
  [mdBtn, jsonBtn, againBtn, delBtn].forEach(b => wrap.appendChild(b));
}

// ---------------------------------------------------------------
// Rendering — history + compare
// ---------------------------------------------------------------

function renderHistory() {
  const list = document.getElementById('history-list');
  const empty = document.getElementById('history-empty');
  list.innerHTML = '';
  if (state.reviews.length === 0) {
    empty.hidden = false;
    document.getElementById('compare-btn').hidden = true;
    return;
  }
  empty.hidden = true;

  state.reviews.forEach(review => {
    const checkbox = h('input', { type: 'checkbox', class: 'history-compare-check' });
    checkbox.dataset.id = review.id;
    checkbox.addEventListener('change', updateCompareButton);

    const main = h('div', { class: 'history-card-main' }, [
      h('div', { class: 'history-card-top' }, [
        h('strong', {}, review.idea.name || 'Untitled idea'),
        h('span', { class: `score-chip band-${scoreBand(review.results.overall.score)}` }, String(review.results.overall.score)),
      ]),
      h('p', { class: 'history-card-tagline' }, review.idea.tagline || review.results.overall.label),
      h('span', { class: 'history-card-date' }, formatDate(review.createdAt)),
    ]);
    main.addEventListener('click', () => {
      state.currentReviewId = review.id;
      saveState();
      navigateTo('results');
    });

    const delBtn = h('button', { class: 'icon-btn', 'aria-label': 'Delete review' }, '🗑️');
    delBtn.addEventListener('click', e => { e.stopPropagation(); confirmDeleteReview(review.id); });

    const card = h('div', { class: 'history-card' }, [checkbox, main, delBtn]);
    list.appendChild(card);
  });

  updateCompareButton();
}

function updateCompareButton() {
  const checked = document.querySelectorAll('.history-compare-check:checked');
  document.getElementById('compare-btn').hidden = checked.length < 2;
}

function openCompareModal(ids) {
  const reviews = ids.map(id => state.reviews.find(r => r.id === id)).filter(Boolean);
  if (reviews.length < 2) return;
  const allAgentIds = AGENTS.map(a => a.id).filter(id => reviews.some(r => r.agentIds.includes(id)));

  const headRow = h('tr', {}, [h('th', {}, ''), ...reviews.map(r => h('th', {}, r.idea.name || 'Untitled'))]);
  const overallRow = h('tr', { class: 'compare-overall-row' }, [
    h('td', {}, 'Overall'),
    ...reviews.map(r => h('td', {}, String(r.results.overall.score))),
  ]);
  const bodyRows = [overallRow, ...allAgentIds.map(aid => {
    const agent = AGENTS_BY_ID[aid];
    return h('tr', {}, [
      h('td', {}, `${agent.emoji} ${agent.name}`),
      ...reviews.map(r => h('td', {}, r.agentIds.includes(aid) ? String(r.results.agents[aid].score) : '—')),
    ]);
  })];

  const table = h('table', { class: 'compare-table' }, [h('thead', {}, headRow), h('tbody', {}, bodyRows)]);
  const closeBtn = h('button', { class: 'btn btn-secondary btn-block' }, 'Close');
  const box = h('div', { class: 'compare-box' }, [
    h('h3', {}, 'Compare ideas'),
    h('div', { class: 'compare-table-wrap' }, table),
    closeBtn,
  ]);
  const close = showModal(box);
  closeBtn.addEventListener('click', close);
}

// ---------------------------------------------------------------
// Idea form
// ---------------------------------------------------------------

function loadIdeaIntoForm(idea, agentIds) {
  navigateTo('new');
  document.getElementById('f-name').value = idea.name || '';
  document.getElementById('f-tagline').value = idea.tagline || '';
  document.getElementById('f-stage').value = idea.stage || 'idea';
  document.getElementById('f-problem').value = idea.problem || '';
  document.getElementById('f-customer').value = idea.customer || '';
  document.getElementById('f-solution').value = idea.solution || '';
  document.getElementById('f-business').value = idea.businessModel || '';
  document.getElementById('f-diff').value = idea.differentiator || '';
  document.getElementById('f-url').value = idea.url || '';
  if (agentIds && agentIds.length) {
    state.settings.lastAgentIds = agentIds;
    saveState();
  }
  renderAgentPicker();
  window.scrollTo(0, 0);
}

function bindIdeaForm() {
  document.getElementById('idea-form').addEventListener('submit', async e => {
    e.preventDefault();
    const agentIds = getSelectedAgentIds();
    if (agentIds.length < 2) {
      showToast('Pick at least 2 reviewers for your panel.');
      return;
    }
    const ideaFields = {
      name: val('f-name').trim(),
      tagline: val('f-tagline').trim(),
      stage: val('f-stage'),
      problem: val('f-problem').trim(),
      customer: val('f-customer').trim(),
      solution: val('f-solution').trim(),
      businessModel: val('f-business').trim(),
      differentiator: val('f-diff').trim(),
      url: val('f-url').trim(),
    };
    if (!ideaFields.name || !ideaFields.problem || !ideaFields.customer || !ideaFields.solution) {
      showToast('Please fill in the required fields.');
      return;
    }
    state.settings.lastAgentIds = agentIds;
    saveState();
    const form = e.target;
    await handleRunPanel(agentIds, ideaFields);
    form.reset();
    document.getElementById('f-stage').value = 'idea';
    renderAgentPicker();
  });
}

// ---------------------------------------------------------------
// Export / import / reset
// ---------------------------------------------------------------

function downloadFile(filename, content, type = 'application/json') {
  const blob = new Blob([content], { type });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  document.body.removeChild(a);
  URL.revokeObjectURL(url);
}

function exportReviewMarkdown(review) {
  const lines = [];
  lines.push(`# ${review.idea.name || 'Untitled idea'}`);
  if (review.idea.tagline) lines.push(`_${review.idea.tagline}_`);
  lines.push('');
  lines.push(`**Overall score:** ${review.results.overall.score}/100 — ${review.results.overall.label}`);
  lines.push('');
  lines.push(review.results.overall.summary);
  lines.push('');
  review.agentIds.forEach(id => {
    const agent = AGENTS_BY_ID[id];
    const r = review.results.agents[id];
    lines.push(`## ${agent.emoji} ${agent.name} — ${r.score}/100`);
    r.bullets.forEach(b => lines.push(`- ${b.type === 'strength' ? '✅' : '⚠️'} ${b.text}`));
    lines.push(`> **Toughest question:** ${r.toughQuestion}`);
    lines.push('');
  });
  lines.push('## Top strengths');
  review.results.strengths.forEach(s => lines.push(`- ${s.text}`));
  lines.push('');
  lines.push('## Red flags');
  review.results.redFlags.forEach(f => lines.push(`- ${f.text}`));
  lines.push('');
  lines.push('## Questions to answer next');
  review.results.nextQuestions.forEach(q => lines.push(`- [ ] ${q.question}`));
  downloadFile(`${slug(review.idea.name)}-review.md`, lines.join('\n'), 'text/markdown');
}

function exportReviewJSON(review) {
  downloadFile(`${slug(review.idea.name)}-review.json`, JSON.stringify(review, null, 2));
}

function exportBackup() {
  downloadFile('ideapanel-backup.json', JSON.stringify(state, null, 2));
  showToast('Backup exported.');
}

function importBackup(e) {
  const file = e.target.files[0];
  if (!file) return;
  const reader = new FileReader();
  reader.onload = () => {
    try {
      const parsed = JSON.parse(reader.result);
      if (!parsed || typeof parsed !== 'object' || !Array.isArray(parsed.reviews)) throw new Error('Invalid backup file');
      state = Object.assign(defaultState(), parsed, {
        settings: Object.assign(defaultState().settings, parsed.settings || {}),
      });
      state.reviews.forEach(r => { if (!Array.isArray(r.checkedQuestions)) r.checkedQuestions = []; });
      saveState();
      applyTheme(state.settings.theme);
      initSettingsForm();
      renderAgentPicker();
      renderHistory();
      renderResults();
      showToast('Backup imported.');
    } catch (err) {
      showToast('Could not import that file — is it a valid IdeaPanel backup?');
    }
  };
  reader.readAsText(file);
  e.target.value = '';
}

function confirmReset() {
  const cancel = h('button', { class: 'btn btn-secondary' }, 'Cancel');
  const del = h('button', { class: 'btn btn-danger' }, 'Reset everything');
  const box = h('div', { class: 'confirm-box' }, [
    h('h3', {}, 'Reset all data?'),
    h('p', {}, 'This deletes every saved idea review and your settings from this browser. This cannot be undone.'),
    h('div', { class: 'confirm-actions' }, [cancel, del]),
  ]);
  const close = showModal(box);
  cancel.addEventListener('click', close);
  del.addEventListener('click', () => {
    localStorage.removeItem(STORAGE_KEY);
    location.reload();
  });
}

function confirmDeleteReview(id) {
  const review = state.reviews.find(r => r.id === id);
  if (!review) return;
  const cancel = h('button', { class: 'btn btn-secondary' }, 'Cancel');
  const del = h('button', { class: 'btn btn-danger' }, 'Delete');
  const box = h('div', { class: 'confirm-box' }, [
    h('h3', {}, 'Delete this review?'),
    h('p', {}, [`"${review.idea.name || 'Untitled idea'}" will be permanently removed.`]),
    h('div', { class: 'confirm-actions' }, [cancel, del]),
  ]);
  const close = showModal(box);
  cancel.addEventListener('click', close);
  del.addEventListener('click', () => {
    state.reviews = state.reviews.filter(r => r.id !== id);
    if (state.currentReviewId === id) state.currentReviewId = state.reviews[0] ? state.reviews[0].id : null;
    saveState();
    close();
    renderHistory();
    renderResults();
    showToast('Review deleted.');
  });
}

// ---------------------------------------------------------------
// Modal + toast
// ---------------------------------------------------------------

function showModal(contentNode) {
  const backdrop = document.getElementById('modal-backdrop');
  const content = document.getElementById('modal-content');
  content.innerHTML = '';
  content.appendChild(contentNode);
  backdrop.hidden = false;
  function onBackdropClick(e) { if (e.target === backdrop) close(); }
  function close() {
    backdrop.hidden = true;
    content.innerHTML = '';
    backdrop.removeEventListener('click', onBackdropClick);
  }
  backdrop.addEventListener('click', onBackdropClick);
  return close;
}

let toastTimer = null;
function showToast(msg, ms = 3200) {
  const t = document.getElementById('toast');
  t.textContent = msg;
  t.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { t.hidden = true; }, ms);
}

// ---------------------------------------------------------------
// Navigation
// ---------------------------------------------------------------

function navigateTo(name) {
  document.querySelectorAll('[data-screen]').forEach(s => { s.hidden = s.id !== `screen-${name}`; });
  document.querySelectorAll('.nav-btn').forEach(b => b.classList.toggle('active', b.dataset.nav === name));
  if (name === 'results') renderResults();
  if (name === 'history') renderHistory();
  window.scrollTo(0, 0);
}

function bindNav() {
  document.getElementById('bottom-nav').addEventListener('click', e => {
    const btn = e.target.closest('.nav-btn');
    if (!btn) return;
    navigateTo(btn.dataset.nav);
  });
  document.getElementById('compare-btn').addEventListener('click', () => {
    const ids = Array.from(document.querySelectorAll('.history-compare-check:checked')).map(c => c.dataset.id);
    openCompareModal(ids);
  });
}

// ---------------------------------------------------------------
// Theme
// ---------------------------------------------------------------

function currentIsDark() {
  const t = state.settings.theme;
  if (t === 'dark') return true;
  if (t === 'light') return false;
  return window.matchMedia('(prefers-color-scheme: dark)').matches;
}

function applyTheme(theme) {
  if (theme === 'auto') document.documentElement.removeAttribute('data-theme');
  else document.documentElement.setAttribute('data-theme', theme);
  document.getElementById('theme-toggle').textContent = currentIsDark() ? '☀️' : '🌙';
  document.querySelectorAll('#theme-switch button').forEach(b => b.classList.toggle('active', b.dataset.theme === theme));
}

function bindTheme() {
  document.getElementById('theme-toggle').addEventListener('click', () => {
    state.settings.theme = currentIsDark() ? 'light' : 'dark';
    saveState();
    applyTheme(state.settings.theme);
  });
  document.getElementById('theme-switch').addEventListener('click', e => {
    const btn = e.target.closest('button');
    if (!btn) return;
    state.settings.theme = btn.dataset.theme;
    saveState();
    applyTheme(state.settings.theme);
  });
  window.matchMedia('(prefers-color-scheme: dark)').addEventListener('change', () => {
    if (state.settings.theme === 'auto') applyTheme('auto');
  });
}

// ---------------------------------------------------------------
// Settings form
// ---------------------------------------------------------------

function initSettingsForm() {
  const s = state.settings;
  const enabledEl = document.getElementById('set-ai-enabled');
  const configEl = document.getElementById('ai-config');
  const providerEl = document.getElementById('set-ai-provider');
  const modelEl = document.getElementById('set-ai-model');
  const keyEl = document.getElementById('set-ai-key');

  enabledEl.checked = !!s.aiEnabled;
  configEl.hidden = !s.aiEnabled;
  providerEl.value = s.aiProvider || 'openai';
  modelEl.value = s.aiModel || '';
  keyEl.value = s.aiKey || '';
}

function bindSettingsForm() {
  const s = state.settings;
  const enabledEl = document.getElementById('set-ai-enabled');
  const configEl = document.getElementById('ai-config');

  enabledEl.addEventListener('change', e => {
    s.aiEnabled = e.target.checked;
    configEl.hidden = !s.aiEnabled;
    saveState();
  });
  document.getElementById('set-ai-provider').addEventListener('change', e => { s.aiProvider = e.target.value; saveState(); });
  document.getElementById('set-ai-model').addEventListener('input', e => { s.aiModel = e.target.value.trim(); saveState(); });
  document.getElementById('set-ai-key').addEventListener('input', e => { s.aiKey = e.target.value.trim(); saveState(); });
  document.getElementById('toggle-key-visibility').addEventListener('click', () => {
    const inp = document.getElementById('set-ai-key');
    inp.type = inp.type === 'password' ? 'text' : 'password';
  });

  document.getElementById('export-json-btn').addEventListener('click', exportBackup);
  document.getElementById('import-json-input').addEventListener('change', importBackup);
  document.getElementById('reset-btn').addEventListener('click', confirmReset);
}

// ---------------------------------------------------------------
// Welcome
// ---------------------------------------------------------------

function initWelcome() {
  if (state.settings.seenWelcome) {
    showApp();
    return;
  }
  document.getElementById('welcome').hidden = false;
  document.getElementById('welcome-start').addEventListener('click', () => {
    state.settings.seenWelcome = true;
    saveState();
    document.getElementById('welcome').hidden = true;
    showApp();
  });
}

function showApp() {
  document.getElementById('app').hidden = false;
  navigateTo('new');
}

// ---------------------------------------------------------------
// Init
// ---------------------------------------------------------------

function init() {
  applyTheme(state.settings.theme);
  renderAgentPicker();
  initSettingsForm();
  bindSettingsForm();
  bindNav();
  bindTheme();
  bindIdeaForm();
  initWelcome();
}

init();

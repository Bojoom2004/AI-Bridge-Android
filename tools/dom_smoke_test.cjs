const fs = require('fs');
const vm = require('vm');
const assert = require('assert');

const source = fs.readFileSync('app/src/main/java/ru/aibridge/app/DomAdapter.kt', 'utf8');
const match = source.match(/return """\n([\s\S]*?)\n\s*"""\.trimIndent\(\)/);
assert(match, 'Cannot extract DOM script from DomAdapter.kt');
const raw = match[1];
const lines = raw.split('\n');
const indent = Math.min(...lines.filter(x => x.trim()).map(x => x.length - x.trimStart().length));
const template = lines.map(x => x.slice(indent)).join('\n');

function runAgent(agent) {
  let now = 100000;
  let interval;
  let response = '';
  let responseNodes = [];
  let fallbackNodes = [];
  const events = [];
  const composer = agent === 'ChatGPT'
    ? { innerText: '', textContent: '', focus() {}, dispatchEvent() {} }
    : { value: '', focus() {}, dispatchEvent() {} };
  const sendButton = { disabled: false, clicked: false, click() { this.clicked = true; } };

  const document = {
    body: {},
    querySelector(selector) {
      if (agent === 'ChatGPT' && selector.includes('contenteditable')) return composer;
      if (agent === 'Qwen' && selector.includes('textarea[placeholder')) return composer;
      if (agent === 'Qwen' && selector === 'button[aria-label="Отправить"]') return sendButton;
      if (selector.includes('stop-button') || selector.includes('Stop') || selector.includes('Остановить') || selector.includes('停止生成')) return null;
      return null;
    },
    querySelectorAll(selector) {
      if (agent === 'ChatGPT' && selector.includes('data-message-author-role')) return [];
      if (agent === 'ChatGPT' && selector.includes('data-markdown-text-style')) return fallbackNodes;
      if (agent === 'Qwen' && selector === '.chat-response-message') return responseNodes;
      if (selector === 'button') return [];
      return [];
    },
    execCommand(_command, _ui, value) { composer.innerText = value; return true; }
  };
  const window = { AIBridge: { postMessage(rawMessage) { events.push(JSON.parse(rawMessage)); } } };
  const context = {
    window, document, location: { href: agent === 'ChatGPT' ? 'https://chatgpt.com/' : 'https://chat.qwen.ai/' },
    DataTransfer: class { setData() {} }, ClipboardEvent: class {}, InputEvent: class {}, KeyboardEvent: class {},
    HTMLTextAreaElement: { prototype: {} }, Date: { now: () => now },
    setInterval(fn) { interval = fn; return 1; }, setTimeout(fn) { fn(); }, clearTimeout() {}
  };
  if (agent === 'Qwen') {
    Object.defineProperty(context.HTMLTextAreaElement.prototype, 'value', {
      set(value) { composer.value = value; }
    });
  }
  const script = template.replace('$agentJs', JSON.stringify(agent));
  new vm.Script(script).runInNewContext(context);
  assert(events.some(e => e.kind === 'ready'), `${agent}: ready event`);
  assert.strictEqual(window.__aiBridgeSend('smoke test task'), true, `${agent}: send returns true`);
  assert(events.some(e => e.kind === 'sent'), `${agent}: sent event`);
  if (agent === 'Qwen') {
    assert.strictEqual(composer.value, 'smoke test task', 'Qwen composer receives text');
    assert.strictEqual(sendButton.clicked, true, 'Qwen send button clicked');
  }
  response = `${agent} generated a sufficiently long stable response for the DOM smoke test.`;
  responseNodes = [{ innerText: response, textContent: response }];
  fallbackNodes = [{ innerText: response, textContent: response }];
  for (let i = 0; i < 8; i++) { now += 1200; interval(); }
  assert(events.some(e => e.kind === 'response' && e.payload === response), `${agent}: stable response event`);
  console.log(`PASS ${agent}: ready → send → stable response`);
}

runAgent('ChatGPT');
runAgent('Qwen');

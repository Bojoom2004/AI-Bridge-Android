package ru.aibridge.app

import org.json.JSONObject

/** DOM automation for ChatGPT and Qwen. Detects the live composer before declaring a session ready. */
object DomAdapter {
    fun script(agent: String): String {
        val agentJs = JSONObject.quote(agent)
        return """
        (() => {
          const agent = $agentJs;
          const emit = (kind, payload = '') => {
            try {
              if (window.AIBridge && typeof window.AIBridge.postMessage === 'function') {
                window.AIBridge.postMessage(JSON.stringify({agent, kind, payload: String(payload)}));
              }
            } catch (_) {}
          };
          const visible = el => !!el && !el.disabled && el.getAttribute('aria-hidden') !== 'true' &&
            (el.getClientRects().length > 0 || el.offsetParent !== null);
          const firstVisible = selectors => {
            for (const selector of selectors) {
              for (const el of document.querySelectorAll(selector)) {
                if (visible(el) && !el.readOnly) return el;
              }
            }
            return null;
          };
          const composer = () => agent === 'ChatGPT'
            ? firstVisible([
                '#prompt-textarea',
                '[data-testid="prompt-textarea"]',
                '[contenteditable="true"][role="textbox"]',
                '[contenteditable="true"]',
                'textarea'
              ])
            : firstVisible([
                'textarea[placeholder*="Qwen" i]',
                'textarea[placeholder*="спросить" i]',
                'textarea[placeholder*="message" i]',
                'textarea',
                '[contenteditable="true"][role="textbox"]',
                '[contenteditable="true"]'
              ]);
          const responseNodes = () => {
            if (agent === 'ChatGPT') {
              const standard = [...document.querySelectorAll('[data-message-author-role="assistant"]')];
              if (standard.length) return standard;
              const testId = [...document.querySelectorAll('[data-testid^="conversation-turn-"] [data-testid*="message"]')];
              if (testId.length) return testId;
              return [...document.querySelectorAll('[data-markdown-text-style="assistant-message"], [class*="markdown"][class*="assistant"], [class*="assistant-message"]')];
            }
            const selectors = [
              '[data-message-author-role="assistant"]',
              '[data-testid*="message"]',
              '.chat-response-message',
              '[class*="chat-response-message"]',
              '[class*="assistant-message"]',
              '[data-testid*="response"]',
              '[class*="message-content"]',
              '[class*="markdown"]'
            ];
            for (const selector of selectors) {
              const nodes = [...document.querySelectorAll(selector)];
              if (nodes.length) return nodes;
            }
            return [];
          };
          const latestText = () => {
            // Qwen periodically changes its message CSS classes. During the
            // capability handshake, use the unique marker as a resilient fallback.
            if (agent === 'Qwen' && active?.expectedMarker) {
              const pageText = document.body?.innerText || '';
              const markerAt = pageText.lastIndexOf(active.expectedMarker);
              if (markerAt >= 0) {
                let report = pageText.slice(markerAt).trim();
                const composerText = composer()?.getAttribute('placeholder') || '';
                if (composerText) report = report.split(composerText)[0].trim();
                return report;
              }
            }
            const nodes = responseNodes();
            const node = nodes[nodes.length - 1];
            return node ? (node.innerText || node.textContent || '').trim() : '';
          };
          let active = window.__aiBridgeState || (window.__aiBridgeState = {
            waiting: false, baseline: '', baselineCount: 0, candidate: '', stableSince: 0,
            sentAt: 0, lastEmit: '', poll: null, readySent: false, loginSent: false,
            expectedMarker: ''
          });
          if (active.pageUrl !== location.href) {
            active.pageUrl = location.href;
            active.readySent = false;
            active.loginSent = false;
            active.waiting = false;
          }
          const isGenerating = () => {
            if (agent === 'Qwen') {
              return !!document.querySelector(
                'button[aria-label*="Stop" i], button[aria-label*="停止" i], .qwen-chat-thinking-status-card-running'
              );
            }
            return !!document.querySelector(
              '[data-testid="stop-button"], button[aria-label*="Stop generating" i], button[aria-label*="Остановить" i]'
            );
          };
          const insertText = (el, text) => {
            el.focus();
            if (el.isContentEditable || el.getAttribute('contenteditable') === 'true') {
              try {
                document.execCommand('selectAll', false, null);
                if (document.execCommand('insertText', false, text)) {
                  el.dispatchEvent(new InputEvent('input', {bubbles:true, inputType:'insertText', data:text}));
                  return;
                }
              } catch (_) {}
              el.textContent = text;
              el.dispatchEvent(new InputEvent('input', {bubbles:true, inputType:'insertText', data:text}));
              return;
            }
            const proto = el instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
            const setter = Object.getOwnPropertyDescriptor(proto, 'value')?.set;
            if (setter) setter.call(el, text); else el.value = text;
            el.dispatchEvent(new InputEvent('input', {bubbles:true, inputType:'insertText', data:text}));
            el.dispatchEvent(new Event('change', {bubbles:true}));
          };
          const sendButton = () => {
            const preferred = agent === 'ChatGPT'
              ? ['button[data-testid="send-button"]', 'button[aria-label*="Send" i]', 'button[aria-label*="Отправить" i]']
              : ['button[aria-label*="Send" i]', 'button[aria-label*="Отправить" i]', 'button[aria-label*="发送" i]'];
            const found = firstVisible(preferred);
            if (found) return found;
            return [...document.querySelectorAll('button')].find(b =>
              visible(b) && /send|отправить|发送/i.test((b.getAttribute('aria-label') || '') + ' ' + (b.innerText || ''))
            ) || null;
          };
          const send = text => {
            const el = composer();
            if (!el) {
              emit('error', 'Поле ввода не найдено. Открой сайт через меню входа и проверь, что чат доступен.');
              return false;
            }
            if (active.waiting) {
              emit('error', 'Предыдущий ответ ещё ожидается; новая отправка не выполнена.');
              return false;
            }
            active.baseline = latestText();
            active.baselineCount = responseNodes().length;
            active.candidate = ''; active.stableSince = 0;
            active.expectedMarker = agent === 'Qwen' && text.includes('CAPABILITY_REPORT')
              ? 'CAPABILITY_REPORT' : '';
            active.waiting = true; active.sentAt = Date.now();
            insertText(el, text);
            const clickSend = () => {
              const btn = sendButton();
              if (btn && !btn.disabled) {
                btn.click();
                emit('sent', 'button');
                return true;
              }
              el.focus();
              el.dispatchEvent(new KeyboardEvent('keydown', {key:'Enter', code:'Enter', keyCode:13, which:13, bubbles:true}));
              el.dispatchEvent(new KeyboardEvent('keyup', {key:'Enter', code:'Enter', keyCode:13, which:13, bubbles:true}));
              emit('sent', 'enter');
              return true;
            };
            if (agent === 'Qwen') setTimeout(clickSend, 300);
            else clickSend();
            return true;
          };
          window.__aiBridgeSend = send;
          window.__aiBridgeStop = () => {
            active.waiting = false;
            const stop = [...document.querySelectorAll('button')].find(b =>
              /stop generating|остановить|停止生成/i.test((b.getAttribute('aria-label') || '') + ' ' + (b.innerText || ''))
            );
            if (stop) stop.click();
            emit('stopped', '');
            return true;
          };
          if (!active.poll) {
            active.poll = setInterval(() => {
              const el = composer();
              if (el && !active.readySent) {
                active.readySent = true;
                active.loginSent = false;
                emit('ready', 'composer=' + el.tagName + ';placeholder=' + (el.getAttribute('placeholder') || el.getAttribute('aria-label') || ''));
              } else if (!el && !active.loginSent) {
                active.loginSent = true;
                emit('login_required', 'Открой сайт и войди в аккаунт. Поле чата пока не обнаружено.');
              }
              if (!active.waiting) return;
              if (Date.now() - active.sentAt > 12 * 60 * 1000) {
                active.waiting = false; emit('timeout', 'Истекло ожидание ответа (12 минут).'); return;
              }
              const nodes = responseNodes();
              const txt = latestText();
              const changed = txt.length >= 12 && (txt !== active.baseline || nodes.length > active.baselineCount);
              if (!changed || isGenerating()) { active.candidate = ''; active.stableSince = 0; return; }
              if (txt !== active.candidate) {
                active.candidate = txt; active.stableSince = Date.now(); return;
              }
              if (Date.now() - active.stableSince >= 5500) {
                active.waiting = false;
                active.expectedMarker = '';
                if (txt !== active.lastEmit) { active.lastEmit = txt; emit('response', txt); }
              }
            }, 1200);
          }
          const el = composer();
          if (el && !active.readySent) {
            active.readySent = true;
            active.loginSent = false;
            emit('ready', 'composer=' + el.tagName + ';placeholder=' + (el.getAttribute('placeholder') || el.getAttribute('aria-label') || ''));
          }
        })();
        """.trimIndent()
    }
}
